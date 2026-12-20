package app.stikling

import app.stikling.account.AccountSession
import app.stikling.account.Login
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordKey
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
        var complete = true
        if (withSettings && !attempt { moveSettings(target.person) }) complete = false
        if (target.role == CollectionRole.Editor && !attempt { moveCollection(source, target.space) }) complete = false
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
        media.withSpaceLock(source) {
            media.withSpaceLock(target) {
                val created = mutableListOf<RecordKey>()
                var moved = false
                try {
                    val kinds = setOf(SyncKinds.PHOTOS, SyncKinds.FILES)
                    for (key in store.readableKeys(source, kinds)) {
                        if (key.kind == SyncKinds.PHOTOS) copyPhoto(source, target, key.id, created)
                        else copyFile(source, target, key.id, created)
                    }
                    left = store.withPullLock { session.ifCurrent(login) { store.moveSignedOut(source, target, zone) } }
                    moved = true
                    // A synced space is empty now. Pulling it again must start from nothing, not from its cursor.
                    if (source != MainSpaces.collection) {
                        session.ifCurrent(login) { store.saveSyncState(source, SyncState(0, "")) }
                    }
                } catch (e: Throwable) {
                    // Copies of a move that never happened would stay here with no record to use them.
                    if (!moved) withContext(NonCancellable) { dropCopies(target, created) }
                    throw e
                }
                finishRemoval(source)
            }
        }
        return left == 0
    }

    // Photo and file ids identify immutable bytes. Fill gaps without replacing a copy already here.
    private suspend fun copyPhoto(source: RecordSpace, target: RecordSpace, id: String, created: MutableList<RecordKey>) {
        val hadThumb = media.hasPhoto(target, id, PhotoSize.Thumbnail)
        val hadFull = media.hasPhoto(target, id, PhotoSize.Full)
        val thumb = if (hadThumb) null else media.photo(source, id, PhotoSize.Thumbnail)
        val full = if (hadFull) null else media.photo(source, id, PhotoSize.Full)
        session.ifCurrent(login) {
            if (!hadThumb || !hadFull) created += RecordKey(target, SyncKinds.PHOTOS, id)
            if (full != null) {
                media.putPhoto(target, id, full, thumb)
            } else {
                if (thumb != null) media.putFetchedPhoto(target, id, PhotoSize.Thumbnail, thumb)
                // A full image that is already here, or was never on this device, can only be queued.
                if (hadFull) media.queuePhotoUpload(target, id)
            }
        }
    }

    private suspend fun copyFile(source: RecordSpace, target: RecordSpace, id: String, created: MutableList<RecordKey>) {
        val had = media.hasFile(target, id)
        val bytes = if (had) null else media.file(source, id)
        session.ifCurrent(login) {
            if (!had) created += RecordKey(target, SyncKinds.FILES, id)
            if (bytes != null) media.putFile(target, id, bytes) else if (had) media.queueFileUpload(target, id)
        }
    }

    private suspend fun dropCopies(target: RecordSpace, created: List<RecordKey>) {
        for (key in created) {
            if (store.find(key) != null) continue
            try {
                if (key.kind == SyncKinds.PHOTOS) media.removePhoto(target, key.id) else media.removeFile(target, key.id)
            } catch (_: Exception) {
                // The next move finds this copy again, or sync frees it as one with no record.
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
