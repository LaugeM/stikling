package app.stikling.photos

import android.database.sqlite.SQLiteFullException
import android.net.Uri
import app.stikling.ActiveRecords
import app.stikling.core.care.SubjectType
import app.stikling.core.media.MediaStore
import app.stikling.core.photos.PhotoDateSource
import app.stikling.core.photos.PhotoWrites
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
import kotlin.time.Clock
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

/** The plant or propagation some photos are for, in the collection it was picked in. */
internal data class PhotoTarget(val space: RecordSpace, val type: SubjectType, val id: String) {
    init {
        require(space.owner == RecordOwner.Collection)
        require(type == SubjectType.Plant || type == SubjectType.Propagation)
    }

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
)

/**
 * Takes photos in and adds them to plants and propagations. It lives as long as the process, so turning the phone or
 * leaving the screen stops nothing, and one photo is handled at a time so many large ones never fill the memory.
 *
 * Every photo first goes to the [PhotoInbox]. From there it is only taken off when its record is saved, so whatever
 * goes wrong, the photo still waits under Add photos.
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
    private val shares = mutableMapOf<String, Job>()

    /** Reads what is waiting. Also finishes or undoes what was going on when the app was last stopped. */
    fun load(): Job = scope.launch(Dispatchers.IO) { turn.withLock { refresh() } }

    /** For a new start of the app: a photo the camera left when the app was closed for good waits with the others. */
    fun recoverCamera(): Job = scope.launch(Dispatchers.IO) {
        turn.withLock {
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
        return work(target) { takeInAndPlace(uris.map { uri -> newId().let { id -> id to { inbox.add(id, uri) } } }, target) }
    }

    /** Photos from the share menu. [token] stays the same when Android starts the share over, so none is added twice. */
    @Synchronized
    fun share(token: String, uris: List<Uri>): Job = shares.getOrPut(token) {
        work(null) {
            takeInAndPlace(uris.mapIndexed { index, uri ->
                val id = UUID.nameUUIDFromBytes("$token/$index".toByteArray()).toString()
                id to { if (!inbox.has(id)) inbox.add(id, uri) }
            }, null)
        }
    }

    /** An empty file for the camera app to write in. */
    fun newCameraFile(): File {
        inbox.camera.mkdirs()
        return File(inbox.camera, "${newId()}.jpg").apply { createNewFile() }
    }

    fun taken(file: File, target: PhotoTarget?): Job = work(target) {
        val id = file.nameWithoutExtension
        val problem = takeIn(file, id)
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

    /** Forgets what the page last said, for when it is closed. */
    fun pageClosed() = current.update { it.copy(page = null) }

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
            turn.withLock {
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
            current.update {
                val left = (it.busy[target] ?: 1) - 1
                it.copy(busy = if (left > 0) it.busy + (target to left) else it.busy - target)
            }
            result?.let { report(target, it) }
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
        try {
            val photos = inbox.list()
            current.update { it.copy(waiting = photos, readFailed = false) }
        } catch (_: IOException) {
            current.update { it.copy(readFailed = true) }
        }
    }

    private suspend fun takeInAndPlace(photos: List<Pair<String, () -> Unit>>, target: PhotoTarget?): PhotoResult {
        val here = mutableListOf<String>()
        val problems = mutableListOf<PhotoProblem>()
        for ((id, add) in photos) {
            val problem = attempt(add)
            if (problem == null) here += id else problems += problem
            if (target == null && problem == null) current.update { it.copy(waiting = inbox.list()) }
        }
        return finish(target, here, problems)
    }

    private suspend fun finish(
        target: PhotoTarget?, ids: List<String>, problems: List<PhotoProblem>, keptByCamera: Boolean = false,
    ): PhotoResult {
        val result = PhotoResult(target, problems = problems.groupingBy { it }.eachCount(), keptByCamera = keptByCamera)
        return if (target == null || ids.isEmpty()) result else place(ids, target, note = null, day = null, result)
    }

    // The camera's file is only kept when there was no room, since then it can still become a photo.
    private fun takeIn(file: File, id: String): PhotoProblem? = attempt { if (!inbox.has(id)) inbox.addTaken(id, file) }
        .also { if (it != PhotoProblem.Full) file.delete() }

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
            try {
                inbox.remove(photos.map { it.id })
                inbox.endPlacing()
            } catch (_: IOException) {
                // The records are saved, so the note stays and the photos are taken off the list the next time it is read.
            }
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

    /** Saves the images and then all the records at once. Gives the number of guessed days, or null with no plant to add to. */
    private suspend fun save(
        photos: List<WaitingPhoto>, target: PhotoTarget, note: String?, day: LocalDate?, who: ActiveRecords, store: RecordStore,
    ): Int? {
        val subject = store.find(target.key)?.takeUnless { (it.data["deletedAt"] ?: JsonNull) != JsonNull } ?: return null
        // A photo whose record was saved just before the app was stopped is already where it belongs
        val fresh = photos.filter { store.find(photoKey(target.space, it.id)) == null }
        val context = WriteContext(target.space, clock.now(), zone(), who.personId, newId)
        val writes = PhotoWrites(context, who.role ?: CollectionRole.Editor).add(subject, fresh.map { it.photo }, note, day)
        val records = writes.filterIsInstance<RecordWrite.New>().map { it.record }
        if (records.isEmpty()) return 0

        inbox.startPlacing(target.space.id, fresh.map { it.id })
        try {
            for (photo in fresh) media().putPhoto(target.space, photo.id, photo.full.readBytes(), photo.thumbnail.readBytes())
            if (active() != who) throw CollectionChanged()
            store.saveLocal(records)
        } catch (e: Exception) {
            undo(store, target.space, fresh.map { it.id })
            throw e
        }
        for (edit in writes.filterIsInstance<RecordWrite.Edit>()) try {
            if (active() == who) store.edit(edit.key, edit.edits)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The photos are saved. Without a chosen cover the newest photo is shown, which is the same one.
        }
        return if (day != null) 0 else fresh.count {
            !it.taken && it.photo.taken(context.now, context.zone).second != PhotoDateSource.Camera
        }
    }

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
