package app.stikling

import app.stikling.account.AccountSession
import app.stikling.account.Login
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.SignInStore
import app.stikling.core.storage.adoptSettings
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

/**
 * Leave the originals usable until every image and file has a copy. Then move the collection's
 * records and their change marks together. If the process stops after that commit, the remaining
 * source marks identify exactly which media to free, even partway through removing a photo.
 * Each part can fail on its own. [move] says whether anything that should have moved is left.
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
    /**
     * Settings go to /me/settings whatever the person's role, but only from the signed-out space.
     * Records and media go to [target] when the person can edit it.
     */
    suspend fun move(source: RecordSpace, target: ActiveRecords, withSettings: Boolean): Boolean {
        var complete = attempt { recover(); true }
        if (target.role == CollectionRole.Editor && !attempt { moveCollection(source, target.space) }) complete = false
        // Last, so the server's record is as fresh as possible when the signed-out fields go onto it.
        if (withSettings && !attempt { moveSettings(target.person) }) complete = false
        return complete
    }

    private suspend fun attempt(step: suspend () -> Boolean): Boolean = try {
        step()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    private suspend fun moveSettings(person: RecordSpace): Boolean {
        if (store.readableKeys(MainSpaces.person, setOf(SyncKinds.SETTINGS)).isEmpty()) return true
        // The server's record goes in first, so a sparse signed-out one only patches it.
        if (pullSettings(person) == null) return false
        return store.withPullLock {
            session.ifCurrent(login) { store.adoptSettings(person, zone, now()) } == 0
        }
    }

    private suspend fun moveCollection(source: RecordSpace, target: RecordSpace): Boolean {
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
            withContext(NonCancellable) { try { recover() } catch (_: Exception) {} }
            throw e
        }
        recover()
        return left == 0
    }

    /**
     * What a move copied is written to the journal first, in a space of its own that no sync reads.
     * Free each copy that has no record in its collection, then empty the journal. A copy with a
     * record is in use, and so is anything this move did not copy.
     */
    private suspend fun recover() {
        val entries = try {
            store.list(JOURNAL, COPY)
        } catch (_: IllegalArgumentException) {
            return
        }
        if (entries.isEmpty()) return
        var clean = true
        for (entry in entries) {
            val data = entry.data
            val space = data["space"]?.jsonPrimitive?.contentOrNull
            val kind = data["kind"]?.jsonPrimitive?.contentOrNull
            val id = data["media"]?.jsonPrimitive?.contentOrNull
            if (space == null || id == null || kind != SyncKinds.PHOTOS && kind != SyncKinds.FILES) continue
            val target = RecordSpace(RecordOwner.Collection, space)
            try {
                media.withSpaceLock(target) {
                    if (store.find(RecordKey(target, kind, id)) == null) {
                        if (kind == SyncKinds.PHOTOS) media.removePhoto(target, id) else media.removeFile(target, id)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                clean = false
            }
        }
        if (clean) store.moveSignedOut(JOURNAL, JOURNAL_DONE, zone, discard = true)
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

    // Photo and file ids identify immutable bytes. Fill gaps without replacing a copy already here.
    private suspend fun copyPhoto(source: RecordSpace, target: RecordSpace, id: String) {
        val hadThumb = media.hasPhoto(target, id, PhotoSize.Thumbnail)
        val hadFull = media.hasPhoto(target, id, PhotoSize.Full)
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
                // Whatever image is here goes up. The upload sends the thumbnail when there is no full one.
                media.queuePhotoUpload(target, id)
            }
        }
    }

    private suspend fun copyFile(source: RecordSpace, target: RecordSpace, id: String) {
        val had = media.hasFile(target, id)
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
