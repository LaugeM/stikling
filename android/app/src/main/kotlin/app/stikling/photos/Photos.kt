package app.stikling.photos

import android.database.sqlite.SQLiteFullException
import android.net.Uri
import app.stikling.ActiveRecords
import app.stikling.core.care.SubjectType
import app.stikling.core.media.MediaStore
import app.stikling.core.photos.PhotoDateSource
import app.stikling.core.photos.PhotoWrites
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import java.io.File
import java.io.IOException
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull

/**
 * The plant or propagation some photos are for, in the collection it was picked in. A [draft] is a plant that isn't
 * saved yet. Its photos wait until [Photos.saveWith] saves it with them.
 */
internal data class PhotoTarget(val space: RecordSpace, val type: SubjectType, val id: String, val draft: Boolean = false) {
    init {
        require(space.owner == RecordOwner.Collection)
        require(!draft || type == SubjectType.Plant)
        require(type == SubjectType.Plant || type == SubjectType.Propagation)
    }

    val draftId = id.takeIf { draft }
    val key = RecordKey(space, if (type == SubjectType.Plant) RecordKinds.plants.name else RecordKinds.propagations.name, id)
}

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
    /** Photos that were lost when the app was stopped, until the person has closed the line about them. */
    val missing: List<MissingPhotos> = emptyList(),
) {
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
    /** New plants whose form was left without saving. A photo that was still on its way to one goes too. */
    private val left = ConcurrentHashMap.newKeySet<String>()
    private val shares = mutableMapOf<String, Job>()
    /** Whether this process has gone on with what the last one left. Only used with the [turn]. */
    private var resumed = false

    /** Reads what is waiting. Also finishes or undoes what was going on when the app was last stopped. */
    fun load(): Job = scope.launch(Dispatchers.IO) { inTurn { refresh() } }

    /** For a new start of the app: a photo the camera left when the app was closed for good waits with the others. */
    fun recoverCamera(): Job = scope.launch(Dispatchers.IO) {
        inTurn {
            for (file in inbox.camera.listFiles().orEmpty()) {
                if (file.length() > 0) takeIn(file, file.nameWithoutExtension)
                else if (clock.now().toEpochMilliseconds() - file.lastModified() > DAY) file.delete()
            }
            refresh()
        }
    }

    /** Photos from the gallery. With a [target] they are added to it at once, otherwise they wait on the page. */
    fun add(uris: List<Uri>, target: PhotoTarget?): Job? {
        if (uris.isEmpty()) return null
        if (isLeft(target?.draftId)) return work(target) { PhotoResult(target) }
        val round = round(newId(), target, uris.map { RoundPhoto(newId(), it) })
        return work(target) { takeInAndPlace(round) }
    }

    /** Photos from the share menu. [token] stays the same when Android starts the share over, so none is added twice. */
    @Synchronized
    fun share(token: String, uris: List<Uri>): Job = shares.getOrPut(token) {
        // With a note from before the app was stopped, this work only has to wait until that round has gone on
        if (inbox.rounds.isNoted(token)) return@getOrPut work(null) { null }
        val round = round(token, null, uris.mapIndexed { index, uri ->
            RoundPhoto(UUID.nameUUIDFromBytes("$token/$index".toByteArray()).toString(), uri)
        })
        work(null) { takeInAndPlace(round) }
    }

    /** Notes the photos at once, before the caller lets go of them. */
    private fun round(id: String, target: PhotoTarget?, photos: List<RoundPhoto>) =
        PhotoRound(id, target, clock.now().toEpochMilliseconds(), photos).also { if (photos.isNotEmpty()) inbox.rounds.start(it) }

    /** An empty file for the camera app to write in. */
    fun newCameraFile(): File {
        inbox.camera.mkdirs()
        return File(inbox.camera, "${newId()}.jpg").apply { createNewFile() }
    }

    fun taken(file: File, target: PhotoTarget?): Job = work(target) {
        val id = file.nameWithoutExtension
        val problem = takeIn(file, id, target?.draftId)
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
     * Saves the new plant [target] with the photos that wait for it, all at once. [plan] gets the photos and gives the
     * records from what is stored now. When it gives none, nothing is saved and the photos keep waiting. So they do
     * when it throws, or when the collection isn't open for [who] any more.
     */
    suspend fun saveWith(target: PhotoTarget, who: ActiveRecords, plan: suspend (RecordStore, List<StoredPhoto>) -> List<RawRecord>) {
        require(target.draft && who.space == target.space)
        inTurn {
            try {
                val store = openStore()
                recover()
                val photos = inbox.list().filter { it.draft == target.id && it.full.length() > 0 && it.thumbnail.length() > 0 }
                val done = media().withSpaceLock(target.space) {
                    store.withPullLock {
                        val records = plan(store, photos.map { it.photo })
                        if (records.isNotEmpty()) saveImagesAnd(records, photos, who, store)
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
        current.update { it.copy(missing = it.missing - missing.toSet()) }
    }

    private fun beginPage(): Boolean {
        while (true) {
            val before = current.value
            if (null in before.busy) return false
            if (current.compareAndSet(before, before.begin(null))) return true
        }
    }

    private fun work(target: PhotoTarget?, block: suspend () -> PhotoResult?): Job {
        current.update { it.begin(target) }
        return running(target, block)
    }

    private fun PhotosState.begin(target: PhotoTarget?) = copy(
        busy = busy + (target to (busy[target] ?: 0) + 1),
        page = if (target == null) null else page,
        button = if (target == null) button else null,
    )

    private fun running(target: PhotoTarget?, block: suspend () -> PhotoResult?) = scope.launch(Dispatchers.IO) {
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
            result = PhotoResult(target, failure = PhotoFailure.NotSaved)
        } finally {
            ended(target, result)
        }
    }

    private fun ended(target: PhotoTarget?, result: PhotoResult?) {
        current.update {
            val left = (it.busy[target] ?: 1) - 1
            it.copy(busy = if (left > 0) it.busy + (target to left) else it.busy - target)
        }
        result?.let { report(target, it) }
    }

    /** Everything here takes turns, and what the last process left goes first. */
    private suspend fun <T> inTurn(block: suspend () -> T): T = turn.withLock {
        if (!resumed) {
            resumed = true
            resume()
        }
        block()
    }

    private suspend fun resume() {
        val rounds = inbox.rounds.cutOff()
        inbox.rounds.releaseUnused()
        if (rounds.isEmpty()) return
        for (round in rounds) current.update { it.begin(round.target) }
        refresh()
        for (round in rounds) {
            var result: PhotoResult? = null
            try {
                result = goOn(round)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The note is still there, so the next start tries again.
            } finally {
                refresh()
                ended(round.target, result)
            }
        }
    }

    private suspend fun goOn(round: PhotoRound): PhotoResult {
        val target = round.target
        if (target != null) signInRead()
        val store = openStore()
        // Signing in moves records to another space, also those saved right before the app was stopped
        val spaces = setOfNotNull(target?.space, active()?.space)
        val saved = round.photos.map { it.id }.filter { id -> spaces.any { store.find(photoKey(it, id)) != null } }
        if (saved.isNotEmpty()) inbox.remove(saved)
        val settled = inbox.rounds.settled(round) + saved
        return takeInAndPlace(round, round.photos.filter { it.id !in settled }, again = true)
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
        try {
            val photos = inbox.list()
            // Read inside the update, so one that is closed meanwhile doesn't come back
            current.update { it.copy(waiting = photos, missing = inbox.rounds.missing(), readFailed = false) }
        } catch (_: IOException) {
            current.update { it.copy(readFailed = true) }
        }
    }

    /** With [again] the app was stopped during the round, and what goes wrong is kept until the person has seen it. */
    private suspend fun takeInAndPlace(
        round: PhotoRound, photos: List<RoundPhoto> = round.photos, again: Boolean = false,
    ): PhotoResult {
        val target = round.target
        val here = mutableListOf<String>()
        val problems = mutableListOf<PhotoProblem>()
        for (photo in photos) {
            if (isLeft(round)) break
            val problem = attempt {
                if (!inbox.has(photo.id)) {
                    if (!inbox.rounds.mayRead(round, photo)) throw PhotoException(PhotoProblem.Unreadable)
                    inbox.add(photo.id, photo.uri, target?.draftId)
                }
            }
            inbox.rounds.readDone(round, photo)
            if (problem == null) here += photo.id else problems += problem
            if (target == null && problem == null) current.update { it.copy(waiting = inbox.list()) }
        }
        if (isLeft(round)) {
            inbox.remove(round.photos.map { it.id })
            inbox.rounds.end(round)
            return PhotoResult(target)
        }
        val told = if (again) emptyList() else problems
        val result = if (target != null && !target.draft && here.isNotEmpty() && !inbox.rounds.mayPlace(round)) {
            // Adding them is what stopped the app, twice. They are safe on the page.
            PhotoResult(target, failure = PhotoFailure.NotSaved)
        } else finish(target, here, told)
        inbox.rounds.end(round, missing = if (again) problems.size else 0)
        return result
    }

    private fun isLeft(round: PhotoRound) = isLeft(round.target?.draftId) || inbox.rounds.isLeft(round)

    private suspend fun finish(
        target: PhotoTarget?, ids: List<String>, problems: List<PhotoProblem>, keptByCamera: Boolean = false,
    ): PhotoResult {
        if (target != null && isLeft(target.draftId)) {
            inbox.remove(ids)
            return PhotoResult(target)
        }
        val result = PhotoResult(target, problems = problems.groupingBy { it }.eachCount(), keptByCamera = keptByCamera)
        if (target?.draft == true) {
            val now = clock.now()
            return result.copy(undated = inbox.list().count { it.id in ids && it.isGuess(now, zone()) })
        }
        return if (target == null || ids.isEmpty()) result else place(ids, target, note = null, day = null, result)
    }

    // The camera's file is only kept when there was no room, since then it can still become a photo.
    private fun takeIn(file: File, id: String, draft: String? = null): PhotoProblem? =
        attempt { if (!inbox.has(id)) inbox.addTaken(id, file, draft) }
        .also { if (it != PhotoProblem.Full || isLeft(draft)) file.delete() }

    private fun isLeft(draft: String?) = draft != null && draft in left

    private fun attempt(add: () -> Unit): PhotoProblem? = try {
        add()
        null
    } catch (e: PhotoException) {
        e.problem
    } catch (_: IOException) {
        PhotoProblem.Full
    }

    private suspend fun place(
        ids: List<String>, target: PhotoTarget, note: String?, day: LocalDate?, result: PhotoResult,
    ): PhotoResult {
        signInRead()
        val who = active()
        if (who == null || who.space != target.space) return result.copy(failure = PhotoFailure.OtherCollection)
        if (!who.canLog) return result.copy(failure = PhotoFailure.NotAllowed)
        val wanted = ids.toSet()
        val photos = inbox.list().filter { it.id in wanted && it.full.length() > 0 && it.thumbnail.length() > 0 }
        val lost = ids.size - photos.size
        try {
            val store = openStore()
            recover()
            // A restore moves the collection's photos behind this lock, and no answer from the server may come between
            // the check of the plant and the save. The locks are always taken in this order.
            val undated = media().withSpaceLock(target.space) {
                store.withPullLock { save(photos, target, note, day, who, store) }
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
    ): Int? {
        val subject = store.find(target.key)?.takeUnless { (it.data["deletedAt"] ?: JsonNull) != JsonNull } ?: return null
        // A photo whose record was saved just before the app was stopped is already where it belongs
        val fresh = photos.filter { store.find(photoKey(target.space, it.id)) == null }
        val context = WriteContext(target.space, clock.now(), zone(), who.personId, newId)
        val writes = PhotoWrites(context, who.role ?: CollectionRole.Editor).add(subject, fresh.map { it.photo }, note, day)
        // The cover is saved with the photo's record, so if it fails the photo still waits and both are tried again.
        val records = writes.map {
            when (it) {
                is RecordWrite.New -> it.record
                is RecordWrite.Edit -> {
                    check(it.key == subject.key)
                    subject.edit(it.edits)
                }
            }
        }
        if (records.isEmpty()) return 0

        saveImagesAnd(records, fresh, who, store)
        return if (day != null) 0 else fresh.count { it.isGuess(context.now, context.zone) }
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
    }
}

private fun Throwable.isNoSpace(): Boolean = generateSequence(this) { it.cause }.take(8).any {
    it is SQLiteFullException || it.message.orEmpty().let { text -> "ENOSPC" in text || "No space left" in text }
}
