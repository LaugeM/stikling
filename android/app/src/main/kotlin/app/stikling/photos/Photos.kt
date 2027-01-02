package app.stikling.photos

import android.database.sqlite.SQLiteFullException
import android.net.Uri
import app.stikling.ActiveRecords
import app.stikling.core.care.SubjectType
import app.stikling.core.lights.RoomScreenEdits
import app.stikling.core.media.MediaStore
import app.stikling.core.photos.PhotoDateSource
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.photos.withPhotoMeasurements
import app.stikling.core.photos.PhotoWrites
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.wishes.WishWrites
import app.stikling.storage.saveWrites
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/**
 * The plant, propagation or wish some photos are for, in the collection it was picked in. A [draft] is one that isn't
 * saved yet. Its photos wait until [Photos.saveWith] saves it with them. A wish that is already stored is a draft too
 * while its form is open, since its new photos wait until the form's Save. The [id] is then the opening of the form's
 * and not the wish's.
 */
internal data class PhotoTarget(val space: RecordSpace, val type: SubjectType, val id: String, val draft: Boolean = false) {
    init {
        require(space.owner == RecordOwner.Collection)
        require(type == SubjectType.Plant || type == SubjectType.Propagation || type == SubjectType.Wish || type == SubjectType.Pot || type == SubjectType.Place)
    }

    val draftId = id.takeIf { draft }
    val key = RecordKey(space, when (type) {
        SubjectType.Plant -> RecordKinds.plants.name
        SubjectType.Propagation -> RecordKinds.propagations.name
        SubjectType.Wish -> RecordKinds.wishes.name
        SubjectType.Pot -> RecordKinds.pots.name
        SubjectType.Place -> "places"

    }, id)
}

/** A photo as the camera or another app gave it, with what is needed to date it if it is kept. */
internal class OriginalPhoto(val file: File, val name: String?, val date: Instant, val taken: Boolean)

/** What became of a named photo the person chose to keep. */
internal enum class KeptPhoto { Added, Later, No }

/** Why photos that are safe on the phone couldn't be added. They stay waiting. */
internal enum class PhotoFailure { NotAllowed, OtherCollection, SubjectGone, NoSpace, NotSaved }

/** What came of one round of adding photos. A new one always has a new [id]. */
internal data class PhotoResult(
    val target: PhotoTarget? = null,
    val added: Int = 0,
    /** Photos whose day is only a guess. */
    val undated: Int = 0,
    val problems: Map<PhotoProblem, Int> = emptyMap(),
    val failure: PhotoFailure? = null,
    /** A photo just taken that there was no room for. The camera's file is kept and tried again. */
    val keptByCamera: Boolean = false,
    /** Photos couldn't be taken off the list. */
    val notDiscarded: Boolean = false,
    /** There is no app to take or choose a photo with. */
    val noApp: Boolean = false,
    /** The phone is too full to open the camera. */
    val noRoom: Boolean = false,
    val id: String = UUID.randomUUID().toString(),
    /** Which open editor requested this result, never persisted or synced. */
    val sourceDraft: String? = null,
    val measureReceipt: String? = null,
    /** On an unmeasured inbox submit the first ordinary history line identifies this particular save. */
    val inboxEntryId: String? = null,
)

internal data class PhotosState(
    /** Null until they have been read. */
    val waiting: List<WaitingPhoto>? = null,
    val readFailed: Boolean = false,
    /** How many jobs are running for each target. Null is the Add photos page. */
    val busy: Map<PhotoTarget?, Int> = emptyMap(),
    /** The latest result of the page, and of a button on some other screen. */
    val page: PhotoResult? = null,
    val button: PhotoResult? = null,
    /** What went wrong with rounds that were cut off when the app was stopped, until the person has closed the line about them. */
    val missing: List<MissingPhotos> = emptyList(),
    /** How many photos are on their way to a plant, propagation or wish. They aren't [waiting], since they have a place to go. */
    val coming: Map<PhotoTarget, Int> = emptyMap(),
    /** What photos are for that the next start tries again, also when the line about them was closed. */
    val later: Set<PhotoTarget> = emptySet(),
) {
    /** Photos that still need a destination, not the ones already picked for an unfinished form. */
    val toSort: Int get() = if (readFailed) 0 else waiting.orEmpty().count { it.draft == null }

    /** The plant a form makes keeps its id, so what is missing also shows on its page. So it does after signing in. */
    fun missingFor(target: PhotoTarget) = missing.filter { one ->
        one.target?.let { it.type == target.type && it.id == target.id } == true
    }
}

/**
 * Takes photos in and adds them to plants and propagations. It lives as long as the process, so turning the phone or
 * leaving the screen stops nothing, and one photo is handled at a time so many large ones never fill the memory.
 *
 * Every photo first goes to the [PhotoInbox]. From there it is only taken off when its record is saved, so whatever
 * goes wrong, the photo still waits under Add photos. Before that a note says which photos are on their way in and
 * where to, so a round goes on by itself after the app was stopped ([PhotoRounds]).
 */
internal class Photos(
    private val scope: CoroutineScope,
    private val inbox: PhotoInbox,
    private val openStore: suspend () -> RecordStore,
    private val media: () -> MediaStore,
    private val active: () -> ActiveRecords?,
    private val saved: (ActiveRecords) -> Unit,
    private val clock: Clock = Clock.System,
    private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
    private val newId: () -> String = { UUID.randomUUID().toString() },
    /** Waits until it is known who is signed in. A photo can come back from the camera to an app that just started. */
    private val signInRead: suspend () -> Unit = {},
) {
    private val current = MutableStateFlow(PhotosState())
    val state = current.asStateFlow()

    // One thing at a time with the inbox and its files
    private val turn = Mutex()
    /** One round at a time. Its photos are fetched without the [turn], since another app can take long to hand one over. */
    private val line = Mutex()
    /** Unfinished rounds with a plant or propagation to go to, by their id. */
    private val coming = ConcurrentHashMap<String, PhotoRound>()
    /** Rounds that couldn't go on in this process, by their id. The next start tries them again. */
    private val stuck = ConcurrentHashMap<String, PhotoRound>()
    /** Those of them the person has closed the line about. */
    private val closed = ConcurrentHashMap.newKeySet<String>()
    /** New plants, and forms for a wish, that were left without saving. A photo that was still on its way to one goes too. */
    private val left = ConcurrentHashMap.newKeySet<String>()
    private val shares = mutableMapOf<String, Job>()
    /** Whether this process has gone on with what the last one left. Only used with the [turn]. */
    private var resumed = false

    /**
     * Reads what is waiting. Also finishes or undoes what was going on when the app was last stopped. What is waiting is
     * in [state] before the job ends, which it does when the rounds that were cut off have gone on.
     */
    fun load(): Job = scope.launch(Dispatchers.IO) {
        inTurn { refresh() }
        line.withLock { }
    }

    /** For a new start of the app: a photo the camera left when the app was closed for good waits with the others. */
    fun recoverCamera(): Job = scope.launch(Dispatchers.IO) {
        inTurn {
            for (file in inbox.camera.listFiles().orEmpty()) {
                if (file.length() > 0) takeIn(file, file.nameWithoutExtension)
                else if (clock.now().toEpochMilliseconds() - file.lastModified() > DAY) file.delete()
            }
            refresh()
        }
        line.withLock { }
    }

    /** Photos from the gallery. With a [target] they are added to it at once, otherwise they wait on the page. */
    fun add(uris: List<Uri>, target: PhotoTarget?): Job? {
        if (uris.isEmpty()) return null
        if (isLeft(target?.draftId)) return work(target) { PhotoResult(target) }
        val round = round(newId(), target, uris.map { RoundPhoto(newId(), it) })
        return takeRound(round)
    }

    /** Photos from the share menu. [token] stays the same when Android starts the share over, so none is added twice. */
    @Synchronized
    fun share(token: String, uris: List<Uri>): Job = shares.getOrPut(token) {
        // With a note from before the app was stopped, this work only has to wait until that round has gone on
        if (inbox.rounds.isNoted(token)) return@getOrPut load()
        if (inbox.rounds.isFinished(token)) return@getOrPut work(null) { PhotoResult() }
        val round = round(token, null, uris.mapIndexed { index, uri ->
            RoundPhoto(UUID.nameUUIDFromBytes("$token/$index".toByteArray()).toString(), uri)
        })
        takeRound(round)
    }

    /** Retry only this sheet's unfinished imports, with their original photo ids and draft token. */
    @Synchronized
    fun retryEntry(form: PhotoTarget): List<Job> {
        require(form.draft && form.type in setOf(SubjectType.Plant, SubjectType.Propagation))
        if (form in current.value.busy || isLeft(form.id)) return emptyList()
        return stuck.values.filter { it.target == form }.map { takeRound(it, retry = true) }
    }

    private fun takeRound(round: PhotoRound, retry: Boolean = false): Job {
        expect(round)
        return scope.launch(Dispatchers.IO) {
            inTurn { }
            line.withLock {
                taking(round) {
                    try {
                        if (retry) {
                            val settled = inbox.rounds.settled(round)
                            takeInAndPlace(round, round.photos.filter { it.id !in settled }, again = true)
                        } else takeInAndPlace(round)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // A failed finish can leave both staged and unfinished photos in this round.
                        // Keep the draft blocked across refreshes until retry or cancellation.
                        if (round.target?.draft == true && !isLeft(round.target.id)) stuck[round.id] = round
                        PhotoResult(round.target, failure = PhotoFailure.NotSaved)
                    }
                }
            }
        }
    }

    /** From here its target is busy, and its photos are on their way and not waiting. */
    private fun expect(round: PhotoRound) {
        if (round.target?.draft == false) coming[round.id] = round
        current.update { it.begin(round.target).copy(coming = comingCounts()) }
    }

    private suspend fun taking(round: PhotoRound, block: suspend () -> PhotoResult?) {
        var result: PhotoResult? = null
        try {
            result = block()
        } finally {
            coming -= round.id
            try {
                inTurn { refresh() }
            } finally {
                ended(round.target, result)
            }
        }
    }

    private fun comingCounts(): Map<PhotoTarget, Int> =
        coming.values.groupBy { it.target!! }.mapValues { (_, rounds) -> rounds.sumOf { it.photos.size } }.filterValues { it > 0 }

    /** Notes the photos at once, before the caller lets go of them. */
    private fun round(id: String, target: PhotoTarget?, photos: List<RoundPhoto>) =
        PhotoRound(id, target, clock.now().toEpochMilliseconds(), photos).also { if (photos.isNotEmpty()) inbox.rounds.start(it) }

    private val roundShutters = ConcurrentHashMap<String, PhotoTarget>()

    fun awaitingShutter(target: PhotoTarget) = roundShutters.containsValue(target)

    /** Note the original target and id before the shutter, so a stopped process never guesses either. */
    @Synchronized
    fun prepareRoundShot(target: PhotoTarget): Pair<PhotoRound, File> {
        check(target !in current.value.busy)
        val who = active()
        check(who != null && who.space == target.space && who.canLog)
        val id = newId()
        val file = inbox.roundShot(id)
        val round = round(id, target, listOf(RoundPhoto(id, Uri.EMPTY, camera = true)))
        if (!inbox.rounds.isNoted(id)) throw IOException("Could not note the capture")
        roundShutters[round.id] = target
        expect(round)
        return round to file
    }

    /** Only the JPEG from ImageCapture enters the inbox; the preview overlay is never drawn into it. */
    fun finishRoundShot(round: PhotoRound, captured: Boolean): Job = scope.launch(Dispatchers.IO) {
        if (roundShutters.remove(round.id) == null) return@launch
        inTurn { }
        line.withLock {
            taking(round) {
                try {
                    if (captured) takeInAndPlace(round) else {
                        inbox.roundShot(round.id).delete()
                        inbox.rounds.end(round)
                        null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    PhotoResult(round.target, failure = PhotoFailure.NotSaved)
                }
            }
        }
    }

    /** An empty file for the camera app to write in. */
    fun newCameraFile(): File {
        inbox.camera.mkdirs()
        return File(inbox.camera, "${newId()}.jpg").apply { createNewFile() }
    }

    /** Copies a photo from the gallery to [file], so it can be named. It isn't taken in and waits nowhere. */
    suspend fun fetchOriginal(uri: Uri, file: File): OriginalPhoto = withContext(Dispatchers.IO) {
        // What the last process left is cleared away first, or it would take this copy with it
        inTurn { }
        val fetched = inbox.fetch(newId(), uri)
        try {
            Files.move(fetched.copy.toPath(), file.toPath(), REPLACE_EXISTING)
        } finally {
            fetched.copy.delete()
        }
        OriginalPhoto(file, fetched.name, fetched.date, taken = false)
    }

    /**
     * Takes in a photo that was named, only after the person chose both a suggestion and to keep the photo. For a form it
     * waits for Save like the form's other photos. One from the camera that there is no room for is kept with the
     * camera's other photos, and waits under Add photos after the next start.
     */
    suspend fun keepIdentification(photo: OriginalPhoto, target: PhotoTarget): KeptPhoto {
        var kept = KeptPhoto.No
        work(target) {
            val id = newId()
            val problem = attempt {
                if (photo.taken) inbox.addTaken(id, photo.file, target.draftId, target.type)
                else inbox.add(id, PhotoInbox.Fetched(photo.file, photo.name, photo.date), target.draftId, target.type)
            }
            val later = problem == PhotoProblem.Full && photo.taken && !isLeft(target.draftId) &&
                photo.file.renameTo(File(inbox.camera.apply { mkdirs() }, "$id.jpg"))
            kept = if (problem == null) KeptPhoto.Added else if (later) KeptPhoto.Later else KeptPhoto.No
            finish(target, if (problem == null) listOf(id) else emptyList(), listOfNotNull(problem), keptByCamera = later)
        }.join()
        return kept
    }

    fun taken(file: File, target: PhotoTarget?): Job = work(target) {
        val id = file.nameWithoutExtension
        val problem = takeIn(file, id, target?.draftId, target?.type)
        finish(target, if (problem == null) listOf(id) else emptyList(), listOfNotNull(problem),
            keptByCamera = problem == PhotoProblem.Full)
    }

    /** The camera was closed without a photo. */
    fun notTaken(file: File) {
        scope.launch(Dispatchers.IO) { file.delete() }
    }

    fun noApp(target: PhotoTarget?) = report(target, PhotoResult(target, noApp = true))

    /** Not even an empty file could be made for the camera. */
    fun noRoom(target: PhotoTarget?) = report(target, PhotoResult(target, noRoom = true))

    /** Adds waiting photos to [target]. Null when the page is already at work, as after a double tap. */
    fun place(ids: List<String>, target: PhotoTarget, note: String?, day: LocalDate?): Job? =
        if (ids.isEmpty() || !beginPage()) null else running(null) { place(ids, target, note, day, PhotoResult(target)) }

    /** Adds the typed measurements in the same transaction as the images and their new history lines.
     * [from] is a private draft on a subject page; null means the ordinary Add photos page. */
    fun placeEntry(
        ids: List<String>, target: PhotoTarget, note: String?, day: LocalDate?, measures: MeasureDraft, from: PhotoTarget? = null, measureReceipt: String? = null,
        angleUser: ActiveRecords? = null, inboxEntryId: String? = null,
    ): Job? {
        require(!target.draft && target.type in setOf(SubjectType.Plant, SubjectType.Propagation))
        require(from == null || from.draft && from.space == target.space && from.type == target.type)
        require(inboxEntryId == null || from == null && !measures.hasInput)
        if (ids.isEmpty() || !beginPage(from)) return null
        val result = PhotoResult(target, sourceDraft = from?.id, measureReceipt = measureReceipt.takeIf { measures.hasInput },
            inboxEntryId = inboxEntryId)
        return running(from, fallback = result) { place(ids, target, note, day, result, measures, angleUser) }
    }

    fun discard(ids: List<String>): Job? = if (ids.isEmpty() || !beginPage()) null else running(null) {
        try {
            inbox.remove(ids)
            null
        } catch (_: IOException) {
            PhotoResult(notDiscarded = true)
        }
    }

    /** Takes off photos that were chosen for the new plant [target], one by one or all of them when its form is left. */
    fun drop(target: PhotoTarget, ids: List<String>? = null): Job {
        require(target.draft)
        if (ids == null) {
            left += target.id
            stuck.values.removeIf { it.target?.draftId == target.id }
            inbox.rounds.leave(target.id)
        }
        return work(target) {
            try {
                inbox.remove(inbox.list().filter { it.draft == target.id && (ids == null || it.id in ids) }.map { it.id })
                null
            } catch (_: IOException) {
                PhotoResult(target, notDiscarded = true)
            }
        }
    }

    /**
     * Saves the new plant or propagation [target] with the photos that wait for it, all at once. [plan] gets the photos and gives the
     * records from what is stored now. When it gives none, nothing is saved and the photos keep waiting. So they do
     * when it throws, or when the collection isn't open for [who] any more. A photo that can't be read before the next
     * start goes to the record then. Its id is [savedAs], when that isn't the target's own.
     */
    suspend fun saveWith(
        target: PhotoTarget, who: ActiveRecords, savedAs: String = target.id, resolvedOwner: () -> String = { savedAs },
        inboxIds: Set<String> = emptySet(), plan: suspend (RecordStore, List<StoredPhoto>) -> List<RawRecord>,
    ) {
        require(target.draft && who.space == target.space)
        // Its own photos have to be here first, also those of a round that was cut off. Others don't matter.
        inTurn { }
        current.first { target !in it.busy }
        inTurn {
            try {
                val store = openStore()
                recover()
                val photos = inbox.list().filter {
                    (it.draft == target.id || it.draft == null && it.id in inboxIds) && it.full.length() > 0 && it.thumbnail.length() > 0
                }
                check(inboxIds.isEmpty() || (target.type == SubjectType.Plant || target.type == SubjectType.Propagation) &&
                    photos.mapTo(mutableSetOf()) { it.id }.containsAll(inboxIds)) { "The selected photos no longer wait here." }
                val done = media().withSpaceLock(target.space) {
                    store.withPullLock {
                        val records = plan(store, photos.map { it.photo })
                        if (records.isNotEmpty()) {
                            val noted = inbox.rounds.saved(target.id, resolvedOwner())
                            try {
                                saveImagesAnd(records, photos, who, store)
                            } catch (e: Exception) {
                                inbox.rounds.notSaved(noted, target.id)
                                throw e
                            }
                        }
                        records.isNotEmpty()
                    }
                }
                if (done) unlist(photos)
            } finally {
                refresh()
            }
        }
    }

    /** Forgets what the page last said, for when it is closed. */
    fun pageClosed() = current.update { it.copy(page = null) }

    /** The person has closed the line about photos that are [missing]. */
    fun missingSeen(missing: List<MissingPhotos>) {
        inbox.rounds.seen(missing)
        for (one in missing) if (one.again) closed += one.round
        current.update { it.copy(missing = it.missing - missing.toSet()) }
    }

    private fun beginPage(target: PhotoTarget? = null): Boolean {
        while (true) {
            val before = current.value
            if (target in before.busy || target != null && target in before.later) return false
            if (current.compareAndSet(before, before.begin(target))) return true
        }
    }

    private fun work(target: PhotoTarget?, block: suspend () -> PhotoResult?): Job {
        current.update { it.begin(target) }
        return running(target, block = block)
    }

    private fun PhotosState.begin(target: PhotoTarget?) = copy(
        busy = busy + (target to (busy[target] ?: 0) + 1),
        page = if (target == null) null else page,
        button = if (target == null) button else null,
    )

    private fun running(target: PhotoTarget?, fallback: PhotoResult = PhotoResult(target), block: suspend () -> PhotoResult?) = scope.launch(Dispatchers.IO) {
        var result: PhotoResult? = null
        try {
            inTurn {
                try {
                    result = block()
                } finally {
                    refresh()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            result = fallback.copy(failure = PhotoFailure.NotSaved)
        } finally {
            ended(target, result)
        }
    }

    private fun ended(target: PhotoTarget?, result: PhotoResult?) {
        current.update {
            val left = (it.busy[target] ?: 1) - 1
            // Review can accept a draft as soon as busy clears. Publish its receipt at the same time.
            it.copy(
                busy = if (left > 0) it.busy + (target to left) else it.busy - target,
                coming = comingCounts(),
                page = if (target == null && result != null) result else it.page,
                button = if (target != null && result != null) result else it.button,
            )
        }
    }

    /** Everything with the inbox takes turns. The first one also sends off what the last process left. */
    private suspend fun <T> inTurn(block: suspend () -> T): T = turn.withLock {
        if (!resumed) {
            resumed = true
            resume()
        }
        block()
    }

    private suspend fun resume() {
        inbox.tidy()
        val rounds = inbox.rounds.cutOff()
        inbox.rounds.releaseUnused()
        if (rounds.isEmpty()) return
        for (round in rounds) {
            val settled = inbox.rounds.settled(round)
            expect(round.copy(photos = round.photos.filter { it.id !in settled }))
        }
        refresh()
        // Nobody gets in line before this has run, so these rounds are first
        line.lock()
        scope.launch(Dispatchers.IO) {
            val silent = mutableSetOf<String?>()
            try {
                for (round in rounds) taking(round) {
                    try {
                        // What went wrong is in the note about it, which is told in more places and until it is closed
                        goOn(round, silent).copy(failure = null)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        stuck[round.id] = round
                        null
                    }
                }
            } finally {
                line.unlock()
            }
        }
    }

    private suspend fun goOn(noted: PhotoRound, silent: MutableSet<String?>): PhotoResult {
        if (noted.target != null) signInRead()
        val round = inTurn { noted.withSavedPlant() }
        val target = round.target
        val rest = inTurn {
            val store = openStore()
            // Signing in moves records to another space, also those saved right before the app was stopped
            val spaces = setOfNotNull(target?.space, active()?.space)
            val saved = round.photos.map { it.id }.filter { id -> spaces.any { store.find(photoKey(it, id)) != null } }
            if (saved.isNotEmpty()) inbox.remove(saved)
            val settled = inbox.rounds.settled(round) + saved
            // One the app was stopped at goes last, so it can't keep the others out
            val tries = inbox.rounds.tries(round)
            round.photos.filter { it.id !in settled }.sortedBy { if (inbox.has(it.id)) -1 else tries[it.id] ?: 0 }
        }
        // A permission to another app's URI expires; our completed camera file does not.
        if (round.photos.any { it.camera } || clock.now().toEpochMilliseconds() - round.at <= MONTH || isLeft(round)) {
            return takeInAndPlace(round, rest, again = true, silent)
        }
        return inTurn {
            val (here, gone) = rest.partition { inbox.has(it.id) }
            val failure = PhotoFailure.NotSaved.takeIf { here.isNotEmpty() && target?.draft == false }
            inbox.rounds.end(round, gone.size, failure, here.map { it.id })
            PhotoResult(target)
        }
    }

    /** A form can be saved while one of its photos still waits for the next start. Then that one goes to what was saved. */
    private suspend fun PhotoRound.withSavedPlant(): PhotoRound {
        if (target?.draft != true) return this
        val savedAs = inbox.rounds.savedAs(this)
        // A form that was saved can come back after a stop and be left. That drops nothing of what was saved.
        if (savedAs == null && isLeft(this)) return this
        val stored = target.copy(id = savedAs ?: target.id, draft = false)
        val space = setOfNotNull(target.space, active()?.space).firstOrNull { openStore().find(stored.copy(space = it).key) != null } ?: return this
        val settled = inbox.rounds.settled(this)
        return copy(target = stored.copy(space = space)).also { round ->
            coming[id] = round.copy(photos = photos.filter { it.id !in settled })
            current.update { it.copy(coming = comingCounts()) }
        }
    }

    private fun report(target: PhotoTarget?, result: PhotoResult) =
        current.update { if (target == null) it.copy(page = result) else it.copy(button = result) }

    private suspend fun refresh() {
        try {
            // The first opening is also what puts the photos from another phone in place
            openStore()
            recover()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The records can't be read now. The photos can still be shown, and the next call tries again.
        }
        show()
    }

    private fun show() = try {
        val photos = inbox.list()
        val ids = photos.mapTo(HashSet()) { it.id }
        val onTheirWay = coming.values.flatMapTo(HashSet()) { round -> round.photos.map { it.id } }
        val waiting = photos.filter { it.id !in onTheirWay }
        // Read inside the update, so one that is closed meanwhile doesn't come back
        current.update {
            it.copy(waiting = waiting, missing = inbox.rounds.missing(ids) + stuck.values.filter { one -> one.id !in closed }
                    .map { one -> MissingPhotos(one.id, one.target, 0, again = true) },
                later = stuck.values.mapNotNullTo(HashSet()) { one -> one.target }, readFailed = false)
        }
    } catch (_: IOException) {
        current.update { it.copy(readFailed = true) }
    }

    /**
     * With [again] the app was stopped during the round, and what goes wrong is kept until the person has seen it. A photo
     * that hangs doesn't hold up the others. The note about the round stays, and the next start tries that photo once more.
     * The apps in [silent] let a photo hang already, so the rest from them are left for the next start without a try,
     * apart from those Stikling may not read any more then.
     */
    private suspend fun takeInAndPlace(
        round: PhotoRound, photos: List<RoundPhoto> = round.photos, again: Boolean = false, silent: MutableSet<String?> = mutableSetOf(),
    ): PhotoResult {
        val target = round.target
        val problems = mutableListOf<PhotoProblem>()
        val later = mutableSetOf<String>()
        for (photo in photos) {
            if (isLeft(round)) break
            takeIn(round, photo, later, silent)?.let { problems += it }
        }
        return inTurn {
            if (isLeft(round)) {
                // A cancelled profile shutter can finish after Close or after rotation. No
                // converter takes its private CameraX file then. Keep the note until it is gone.
                for (shot in round.photos.filter { it.camera }) {
                    val file = inbox.roundShot(shot.id)
                    if (file.exists() && !file.delete()) throw IOException("Could not discard the camera file")
                }
                inbox.remove(round.photos.map { it.id })
                inbox.rounds.end(round)
                return@inTurn PhotoResult(target)
            }
            // One that waits for a form or on the page can have been used or discarded since it was read
            val here = photos.map { it.id }.filter(inbox::has)
            val told = if (again) emptyList() else problems
            val adds = target != null && !target.draft && here.isNotEmpty()
            val mayPlace = !adds || inbox.rounds.mayPlace(round)
            val result = if (!mayPlace) {
                // Adding them is what stopped the app, twice. They are safe on the page.
                PhotoResult(target, failure = PhotoFailure.NotSaved)
            } else finish(target, here, told, keptByCamera = later.isNotEmpty() && round.photos.any { it.camera })
            if (later.isNotEmpty()) {
                stuck[round.id] = round
                // How the others went is said now. After a stop, those that can't be read are counted when the whole round is done.
                try {
                    if (adds && mayPlace) inbox.rounds.placeDone(round)
                    if (!again) inbox.rounds.settle(round.photos.map { it.id } - later)
                    else result.failure?.let { inbox.rounds.notAdded(round, it, here) }
                } catch (_: IOException) {
                }
            } else {
                if (again) inbox.rounds.end(round, problems.size, result.failure, here) else inbox.rounds.end(round)
                stuck.remove(round.id)
            }
            result
        }
    }

    /**
     * Takes in one photo of [round], and only takes the turn when the other app has handed it over. One that hangs is
     * put in [later] when the next start tries it again, and its app in [silent].
     */
    private suspend fun takeIn(round: PhotoRound, photo: RoundPhoto, later: MutableSet<String>, silent: MutableSet<String?>): PhotoProblem? {
        val rounds = inbox.rounds
        if (inTurn { inbox.has(photo.id) || photo.id in rounds.settled(round) }) {
            rounds.readDone(round, photo)
            return null
        }
        if (photo.camera) return inTurn {
            val file = inbox.roundShot(photo.id)
            // The app was stopped before the camera wrote the photo. It never comes, so there is nothing to try again.
            val problem = if (!file.exists()) PhotoProblem.Unreadable else takeIn(file, photo.id, round.target?.draftId, round.target?.type)
            if (problem == PhotoProblem.Full) later += photo.id
            if (problem == null) rounds.readDone(round, photo)
            problem
        }
        // One that can't be read at the next start, like most shared photos, gets a short try now
        val hurried = photo.uri.authority in silent
        if (hurried && rounds.isTriedAgain(round, photo)) {
            later += photo.id
            return null
        }
        var read = false
        var hangs = false
        val problem = attempt {
            if (!rounds.mayRead(round, photo)) throw PhotoException(PhotoProblem.Unreadable)
            read = true
            val fetched = try {
                inbox.fetch(photo.id, photo.uri, hurried)
            } catch (e: PhotoHangs) {
                hangs = true
                silent += photo.uri.authority
                throw e
            }
            inTurn {
                inbox.add(photo.id, fetched, round.target?.draftId, round.target?.type)
                if (round.target == null) show()
            }
        }
        if (problem == null) rounds.readDone(round, photo) else if (read) rounds.readFailed(round, photo)
        if (!hangs || !rounds.isTriedAgain(round, photo)) return problem
        later += photo.id
        return null
    }

    // Only what still waits for a form can be left. A round that goes to something saved has no form any more.
    private fun isLeft(round: PhotoRound) =
        round.target?.draft == true && (isLeft(round.target.draftId) || inbox.rounds.isLeft(round))

    private suspend fun finish(
        target: PhotoTarget?, ids: List<String>, problems: List<PhotoProblem>, keptByCamera: Boolean = false,
    ): PhotoResult {
        if (target != null && isLeft(target.draftId)) {
            inbox.remove(ids)
            return PhotoResult(target)
        }
        val result = PhotoResult(target, problems = problems.groupingBy { it }.eachCount(), keptByCamera = keptByCamera)
        // A pot or wish has no dated history entries.
        if (target?.draft == true && (target.type in setOf(SubjectType.Wish, SubjectType.Pot, SubjectType.Place))) return result
        if (target?.draft == true) {
            val now = clock.now()
            return result.copy(undated = inbox.list().count { it.id in ids && it.isGuess(now, zone()) })
        }
        return if (target == null || ids.isEmpty()) result else place(ids, target, note = null, day = null, result)
    }

    // The camera's file is only kept when there was no room, since then it can still become a photo.
    private fun takeIn(file: File, id: String, draft: String? = null, draftType: SubjectType? = null): PhotoProblem? =
        attempt { if (!inbox.has(id)) inbox.addTaken(id, file, draft, draftType) }
        .also { if (it != PhotoProblem.Full || isLeft(draft)) file.delete() }

    private fun isLeft(draft: String?) = draft != null && draft in left

    private inline fun attempt(add: () -> Unit): PhotoProblem? = try {
        add()
        null
    } catch (e: PhotoException) {
        e.problem
    } catch (_: IOException) {
        PhotoProblem.Full
    }

    private suspend fun place(
        ids: List<String>, target: PhotoTarget, note: String?, day: LocalDate?, result: PhotoResult,
        measures: MeasureDraft = MeasureDraft(), angleUser: ActiveRecords? = null,
    ): PhotoResult {
        signInRead()
        val who = active()
        if (who == null || who.space != target.space) return result.copy(failure = PhotoFailure.OtherCollection)
        // Helpers may review a Same angle shot before adding it. A change of role or account
        // while queued must never turn an editor submit into a helper note.
        if (angleUser != null && who != angleUser) return result.copy(failure = PhotoFailure.NotAllowed)
        val needsEditor = (result.sourceDraft != null && angleUser == null) || measures.hasInput || target.type in setOf(SubjectType.Pot, SubjectType.Place)
        if (!who.canLog || needsEditor && !who.canEdit) return result.copy(failure = PhotoFailure.NotAllowed)
        val wanted = ids.toSet()
        val waiting = inbox.list()
        // A tap from before a retry finished must not save only the photos that were visible then.
        if (result.sourceDraft != null) {
            val form = target.copy(id = result.sourceDraft, draft = true)
            if (stuck.values.any { it.target == form } || waiting.any {
                    it.draft == form.id && it.draftType == form.type && it.id !in wanted
                }) return result.copy(failure = PhotoFailure.NotSaved)
        }
        val photos = waiting.filter { it.id in wanted && it.full.length() > 0 && it.thumbnail.length() > 0 &&
            (result.sourceDraft == null || it.draft == result.sourceDraft && it.draftType == target.type) }
        val lost = ids.size - photos.size
        // Never attach the readings to some other day just because a selected image is missing.
        if (lost != 0 && (measures.hasInput || result.sourceDraft != null || result.inboxEntryId != null)) return result.copy(failure = PhotoFailure.NotSaved)
        try {
            val store = openStore()
            recover()
            // A restore moves the collection's photos behind this lock, and no answer from the server may come between
            // the check of the plant and the save. The locks are always taken in this order.
            val undated = media().withSpaceLock(target.space) {
                save(photos, target, note, day, who, store, measures, result.measureReceipt, result.inboxEntryId)
            } ?: return result.copy(failure = PhotoFailure.SubjectGone)
            unlist(photos)
            saved(who)
            val problems = if (lost == 0) result.problems
                           else result.problems + (PhotoProblem.Unreadable to (result.problems[PhotoProblem.Unreadable] ?: 0) + lost)
            return result.copy(added = photos.size, undated = undated, problems = problems)
        } catch (e: CancellationException) {
            throw e
        } catch (_: CollectionChanged) {
            return result.copy(failure = PhotoFailure.OtherCollection)
        } catch (e: Exception) {
            return result.copy(failure = if (e.isNoSpace()) PhotoFailure.NoSpace else PhotoFailure.NotSaved)
        }
    }

    private fun unlist(photos: List<WaitingPhoto>) = try {
        inbox.remove(photos.map { it.id })
        inbox.endPlacing()
    } catch (_: IOException) {
        // The records are saved, so the note stays and the photos are taken off the list the next time it is read.
    }

    /** Saves the images and then all the records at once. If anything goes wrong, nothing is saved. */
    private suspend fun saveImagesAnd(records: List<RawRecord>, photos: List<WaitingPhoto>, who: ActiveRecords, store: RecordStore) {
        val space = who.space
        if (photos.isNotEmpty()) inbox.startPlacing(space.id, photos.map { it.id })
        try {
            for (photo in photos) media().putPhoto(space, photo.id, photo.full.readBytes(), photo.thumbnail.readBytes())
            if (active() != who) throw CollectionChanged()
            store.saveLocal(records)
        } catch (e: Exception) {
            if (photos.isNotEmpty()) undo(store, space, photos.map { it.id })
            throw e
        }
    }

    /** Adds the photos. Gives the number of guessed days, or null with no plant to add to. */
    private suspend fun save(
        photos: List<WaitingPhoto>, target: PhotoTarget, note: String?, day: LocalDate?, who: ActiveRecords, store: RecordStore,
        measures: MeasureDraft, measureReceipt: String?, inboxEntryId: String?,
    ): Int? {
        var fresh = emptyList<WaitingPhoto>()
        return store.saveWrites(
            checkCurrent = { if (active() != who) throw CollectionChanged() },
            gone = ::IllegalStateException,
            persist = { records -> saveImagesAnd(records, fresh, who, store) },
        ) {
            val subject = store.find(target.key)?.takeIf { target.type == SubjectType.Place || !it.isDeleted() }
                ?: return@saveWrites emptyList<RecordWrite>() to null
            // A wish that was marked as got has moved its photos on, so one that comes late follows them
            val became = if (target.type != SubjectType.Wish) null
                else WishWrites.became(subject)?.let { store.find(it) }?.takeUnless(RawRecord::isDeleted)
            // A photo whose record was saved just before the app was stopped is already where it belongs
            fresh = photos.filter { store.find(photoKey(target.space, it.id)) == null }
            val context = WriteContext(target.space, clock.now(), zone(), who.personId, newId)
            val writes = if (target.type == SubjectType.Place) {
                // A shelf file can finish after the form was saved. Resolve merges again under
                // this lock, including a loop's survivor; an ordinary deletion has no destination.
                val owner = if (subject.isLiveForLinks()) target.id else {
                    RoomScreenEdits.places(store.list(target.space,"places"),context).find(target.id)?.id
                        ?: return@saveWrites emptyList<RecordWrite>() to null
                }
                app.stikling.core.shelves.ShelfPhotoRules.recordPhotos(owner,fresh.map {it.photo},emptyList(),
                    if(who.canEdit) CollectionRole.Editor else who.role ?: CollectionRole.Viewer,context)
            } else {
                val role = who.role ?: CollectionRole.Editor
                if (inboxEntryId != null) {
                    // A replay, a tombstone or a photo placed elsewhere cannot acknowledge someone else's note.
                    require(fresh.isNotEmpty() && fresh.size == photos.size)
                    require(store.find(RecordKey(who.space, RecordKinds.timeline.name, inboxEntryId)) == null)
                }
                val plan = PhotoWrites(context, role).add(subject, fresh.map { it.photo }, note, day, became, inboxEntryId)
                if (measures.hasInput) {
                    require(fresh.size == photos.size)
                    if (measureReceipt != null) require(store.find(RecordKey(who.space, RecordKinds.measurements.name, measureReceipt)) == null)
                    plan.withPhotoMeasurements(context, role, measures, store.list(who.space, RecordKinds.ownMeasureKinds.name), measureReceipt)
                } else plan
            }
            // The cover is saved with the photo's record, so if it fails the photo still waits and both are tried again.
            check(writes.filterIsInstance<RecordWrite.Edit>().all { it.key == subject.key })
            val guesses = if (day != null || target.type in setOf(SubjectType.Wish, SubjectType.Pot, SubjectType.Place)) 0 else fresh.count { it.isGuess(context.now, context.zone) }
            writes to guesses
        }.second
    }

    /** True when neither the camera nor Stikling's own button says which day the photo is from. */
    private fun WaitingPhoto.isGuess(now: Instant, zone: TimeZone) = !taken && photo.taken(now, zone).second != PhotoDateSource.Camera

    /** Frees images that got no record. If the records can't be asked, the note stays and the next call tries again. */
    private suspend fun undo(store: RecordStore, space: RecordSpace, ids: List<String>) {
        try {
            for (id in ids) if (store.find(photoKey(space, id)) == null) media().removePhoto(space, id)
            inbox.endPlacing()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** What was being placed when the app was stopped: a photo with a record is done, and the others go back to waiting. */
    private suspend fun recover() {
        val (collection, ids) = inbox.placing() ?: return
        val space = RecordSpace(RecordOwner.Collection, collection)
        val store = openStore()
        media().withSpaceLock(space) {
            store.withPullLock {
                // Signing in moves records to another space, also those saved right before the app was stopped
                val spaces = setOfNotNull(space, active()?.space)
                for (id in ids) {
                    if (spaces.any { store.find(photoKey(it, id)) != null }) inbox.remove(listOf(id))
                    else media().removePhoto(space, id)
                }
            }
        }
        inbox.endPlacing()
    }

    private fun photoKey(space: RecordSpace, id: String) = RecordKey(space, RecordKinds.photos.name, id)

    private class CollectionChanged : Exception()

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
        /** A round older than this isn't gone on with. */
        const val MONTH = 30 * DAY
    }
}

private fun Throwable.isNoSpace(): Boolean = generateSequence(this) { it.cause }.take(8).any {
    it is SQLiteFullException || it.message.orEmpty().let { text -> "ENOSPC" in text || "No space left" in text }
}
