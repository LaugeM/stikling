package app.stikling

import app.stikling.account.AccountSession
import app.stikling.account.Login
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.SignInStore
import app.stikling.core.storage.adoptSettings
import app.stikling.core.storage.isDeletedToAll
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.SyncKinds
import app.stikling.core.sync.SyncState
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

/** How far moving a space got. */
internal enum class Moved {
    /** Nothing that should move is left. */
    All,

    /** Something is left that another try can't move before the person or the server changes something. */
    Waiting,

    /** Something went wrong that another try soon could get past. */
    Failed,
}

/** A record here that isn't deleted, or one that can't be read and so may not be. */
internal suspend fun RecordStore.holdsRecords(space: RecordSpace): Boolean = SyncKinds.collection.any { kind ->
    try {
        list(space, kind).any { !it.data.isDeletedToAll() }
    } catch (_: IllegalArgumentException) {
        true
    } catch (_: IllegalStateException) {
        true
    }
}

/** Photos or files whose records have moved on, while freeing them here was interrupted. */
internal suspend fun RecordStore.holdsMovedMedia(space: RecordSpace): Boolean =
    pending(space, setOf(SyncKinds.PHOTOS, SyncKinds.FILES), Int.MAX_VALUE, null).any { !it.unreadable && it.record == null }

/**
 * Leave the originals usable until every image and file has a copy. Then move the collection's
 * records and their change marks together. If the process stops after that commit, the remaining
 * source marks identify exactly which media to free, even partway through removing a photo.
 * Each part can fail on its own. [move] says whether anything is left.
 */
internal class SignedOutRecords(
    private val store: SignInStore,
    private val media: MediaStore,
    private val session: AccountSession,
    private val login: Login,
    private val zone: TimeZone,
    private val now: () -> Instant,
    /** Brings the server's settings into the person's space first. Null when it can't be read. */
    private val pullSettings: suspend (RecordSpace) -> Int?,
) {
    /** Something was moved, so the screens have to read again. */
    var changed = false
        private set

    /**
     * Settings go to /me/settings whatever the person's role, but only from the signed-out space.
     * Records and media go to [target] when the person can edit it, and wait here when not.
     */
    suspend fun move(source: RecordSpace, target: ActiveRecords): Moved {
        val recovered = attempt { target.collectionId?.let { recover(target.space) }; true }
        if (recovered == Moved.Failed) return recovered
        val steps = mutableListOf(recovered)
        steps += attempt {
            if (target.role == CollectionRole.Editor) moveCollection(source, target.space)
            else {
                // An earlier move can have stopped before it freed the media that had moved.
                media.withSpaceLock(source) { finishRemoval(source) }
                !store.holdsRecords(source)
            }
        }
        // Last, so the server's record is as fresh as possible when the signed-out fields go onto it.
        if (source == MainSpaces.collection) steps += attempt { moveSettings(target.person) }
        return steps.max()
    }

    /** Nothing is copied or adopted here. These are source receipts left by an earlier record commit. */
    suspend fun finishCommitted(source: RecordSpace, target: RecordSpace): Moved = attempt {
        recover(target)
        media.withSpaceLock(source) { finishRemoval(source) }
        true
    }

    /** [step] answers whether everything moved. */
    private suspend fun attempt(step: suspend () -> Boolean): Moved = try {
        if (step()) Moved.All else Moved.Waiting
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Moved.Failed
    }

    suspend fun settingsOnly(person: RecordSpace): Moved = attempt { moveSettings(person) }

    private suspend fun moveSettings(person: RecordSpace): Boolean {
        if (store.readableKeys(MainSpaces.person, setOf(SyncKinds.SETTINGS)).isEmpty()) return true
        // The server's record goes in first, so a sparse signed-out one only patches it.
        if (pullSettings(person) == null) return false
        changed = true
        return store.withPullLock {
            session.ifCurrent(login) { store.adoptSettings(person, zone, now()) } == 0
        }
    }

    private suspend fun moveCollection(source: RecordSpace, target: RecordSpace): Boolean {
        if (store.readableKeys(source, SyncKinds.collection.toSet()).isNotEmpty()) changed = true
        var left = 0
        try {
            media.withSpaceLock(source) {
                media.withSpaceLock(target) {
                    val kinds = setOf(SyncKinds.PHOTOS, SyncKinds.FILES)
                    for (key in store.readableKeys(source, kinds)) {
                        if (key.kind == SyncKinds.PHOTOS) copyPhoto(source, target, key.id)
                        else copyFile(source, target, key.id)
                    }
                    left = store.withPullLock { session.ifCurrent(login) { store.moveSignedOut(source, target, zone) } }
                    // A synced space is empty now. Pulling it again must start from nothing, not from its cursor.
                    if (source != MainSpaces.collection) {
                        session.ifCurrent(login) { store.saveSyncState(source, SyncState(0, "")) }
                    }
                    finishRemoval(source)
                }
            }
        } catch (e: Throwable) {
            // Copies of a move that never happened have no record to use them. Free them now. If
            // that fails, or the process stops first, the journal frees them at the next run.
            withContext(NonCancellable) { try { recover(target) } catch (_: Exception) {} }
            throw e
        }
        recover(target)
        return left == 0
    }

    /**
     * What a move copied is written to the journal first, in a space of its own that no sync reads.
     * Free each copy that has no record in its collection, then empty the journal. A copy with a
     * record is in use, and so is anything this move did not copy.
     */
    suspend fun recover(authorized: RecordSpace) {
        // A journal that cannot be read is not an empty journal. Let the caller fail the run
        // before any remote pull could attach an unverified local image to a new record.
        val entries = store.list(JOURNAL, COPY)
        if (entries.isEmpty()) return
        // Old releases share this journal between destinations. Do not repair or remove another
        // person's media or receipt. Completed entries can be removed together when all are settled.
        val outstanding = entries.filter { it.data["handled"] != JsonPrimitive(true) }
        check(outstanding.all { (it.data["space"] as? JsonPrimitive)?.let { value -> value.isString && !value.contentOrNull.isNullOrBlank() } == true }) {
            "Unknown destination in the copy journal"
        }
        val mixed = outstanding.any { it.data["space"] != JsonPrimitive(authorized.id) }
        var cleanupError: Exception? = null
        for (entry in outstanding) {
            val data = entry.data
            if (data["space"] != JsonPrimitive(authorized.id)) continue
            val space = data["space"]?.jsonPrimitive?.contentOrNull
            val kind = data["kind"]?.jsonPrimitive?.contentOrNull
            val id = data["media"]?.jsonPrimitive?.contentOrNull
            check(space != null && id != null && (kind == SyncKinds.PHOTOS || kind == SyncKinds.FILES)) {
                "Unreadable copy journal entry"
            }
            val target = RecordSpace(RecordOwner.Collection, space)
            try {
                media.withSpaceLock(target) {
                    if (store.find(RecordKey(target, kind, id)) == null) {
                        if (kind == SyncKinds.PHOTOS) media.removePhoto(target, id) else media.removeFile(target, id)
                    }
                }
                if (mixed) {
                    val done = JsonObject(data + ("handled" to JsonPrimitive(true)))
                    store.saveLocal(listOf(RawRecord.read(JOURNAL, COPY, done.toString())))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // In particular, never continue from a failed unlink to SyncEngine.syncAll:
                // a pull can create a matching id and its media queue could then send the old bytes.
                cleanupError = e
            }
        }
        cleanupError?.let { throw it }
        if (!mixed) store.moveSignedOut(JOURNAL, JOURNAL_DONE, zone, discard = true)
    }

    private suspend fun journal(target: RecordSpace, kind: String, id: String) {
        val entry = JsonObject(mapOf(
            "id" to JsonPrimitive(UUID.randomUUID().toString()),
            "space" to JsonPrimitive(target.id),
            "kind" to JsonPrimitive(kind),
            "media" to JsonPrimitive(id),
        ))
        store.saveLocal(listOf(RawRecord.read(JOURNAL, COPY, entry.toString())))
    }

    // Photo and file ids identify immutable bytes. Fill gaps without replacing a readable copy already here.
    private suspend fun copyPhoto(source: RecordSpace, target: RecordSpace, id: String) {
        val hadThumb = media.readsPhoto(target, id, PhotoSize.Thumbnail)
        val hadFull = media.readsPhoto(target, id, PhotoSize.Full)
        val thumb = if (hadThumb) null else media.photo(source, id, PhotoSize.Thumbnail)
        val full = if (hadFull) null else media.photo(source, id, PhotoSize.Full)
        session.ifCurrent(login) {
            if (full != null) {
                journal(target, SyncKinds.PHOTOS, id)
                media.putPhoto(target, id, full, thumb)
            } else {
                if (thumb != null) {
                    // Without a full image of its own here, this thumbnail is a copy the journal must know.
                    if (!hadFull) journal(target, SyncKinds.PHOTOS, id)
                    media.putFetchedPhoto(target, id, PhotoSize.Thumbnail, thumb)
                }
                // A thumbnail can be all there is of the photo, so that is sent too, as on the web.
                media.queuePhotoUpload(target, id)
            }
        }
    }

    private suspend fun copyFile(source: RecordSpace, target: RecordSpace, id: String) {
        val had = media.readsFile(target, id)
        val bytes = if (had) null else media.file(source, id)
        session.ifCurrent(login) {
            if (bytes != null) {
                journal(target, SyncKinds.FILES, id)
                media.putFile(target, id, bytes)
            } else if (had) {
                media.queueFileUpload(target, id)
            }
        }
    }

    // Only a mark with no record is media to free. An unreadable row keeps its mark and stays.
    private suspend fun finishRemoval(source: RecordSpace) {
        val kinds = setOf(SyncKinds.PHOTOS, SyncKinds.FILES)
        var after: RecordKey? = null
        while (true) {
            val batch = store.pending(source, kinds, 100, after)
            if (batch.isEmpty()) return
            after = batch.last().key
            val moved = batch.filter { !it.unreadable && it.record == null }
            for (entry in moved) {
                session.ifCurrent(login) {
                    if (entry.key.kind == SyncKinds.PHOTOS) media.removePhoto(source, entry.key.id)
                    else media.removeFile(source, entry.key.id)
                }
            }
            session.ifCurrent(login) { store.markSent(moved) }
        }
    }
}

private const val COPY = "mediaCopy"
private val JOURNAL = RecordSpace(RecordOwner.Collection, "media-copies")
private val JOURNAL_DONE = RecordSpace(RecordOwner.Collection, "media-copies-done")
