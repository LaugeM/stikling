package app.stikling.core.media

import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RestoreBatch
import app.stikling.core.storage.WaitingItem
import app.stikling.core.sync.FileRules
import app.stikling.core.sync.PhotoRules
import app.stikling.core.sync.PhotoSize
import kotlin.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A photo or file on one of the lists to send to the server, with when it was first put there. The
 * time lets sync drop an entry whose record never arrived (the web app's ORPHAN_AFTER). Every call
 * that queues the id again gives the entry a new [mark] and keeps the time, so sync only takes off
 * the entries that weren't queued again while it was sending them, as [app.stikling.core.storage.RecordStore.markSent] does.
 */
data class MediaUpload(val id: String, val queuedAt: Instant, val mark: String)

/**
 * The bytes of photo images and attached files on the device, by collection, and the lists of the
 * ones that may not have reached the server yet. The web app keeps the same things in `photoBlobs`,
 * `photoUploads`, `fileBlobs` and `fileUploads` in `db.js`.
 *
 * A photo has two images, [PhotoSize.Full] and [PhotoSize.Thumbnail], kept by the photo's id. A
 * file has one set of bytes, kept by the file's id. Bytes are kept exactly as given: the store
 * doesn't check or convert the format. Ids are the lowercase GUIDs records use, and every space is
 * a collection.
 *
 * There is no list of photos to fetch. Which photos still need a thumbnail follows from the photo
 * records and [photosWithThumbnail], so it can't drift from them.
 *
 * A reader sees an image or file whole or not at all, never half written. A call that writes bytes
 * and a list entry puts the entry on the list first, so a crash in between leaves an entry without
 * bytes, which sync takes off the list, rather than bytes that never reach the server. A photo's
 * full image is written after its thumbnail, so a full image here means both were written.
 *
 * Freeing the images or bytes of a deleted record and bringing a record back must not overlap, or
 * the only copy of an image could be freed while its record is live again. Both take
 * [withSpaceLock]: whoever frees reads the record again inside it and frees only when it is still
 * deleted, and Put back and a backup restore write the record and queue its upload inside it.
 */
interface MediaStore {
    /** Under withSpaceLock and with sync paused. Undo the media and upload changes if the restore fails. */
    suspend fun <T> duringRestore(space: RecordSpace, block: suspend (RestoreBatch?) -> T): T

    /** Finish staging inside [duringRestore] before committing the records and their receipt. */
    suspend fun flushRestore(space: RecordSpace) {}

    /** Used to check actual ZIP sizes before writing. Disk stores can avoid loading the bytes. */
    suspend fun photoBytes(space: RecordSpace, id: String, size: PhotoSize): Long? =
        photo(space, id, size)?.size?.toLong()

    suspend fun fileBytes(space: RecordSpace, id: String): Long? = file(space, id)?.size?.toLong()

    /** The image, or null when it isn't on this device. */
    suspend fun photo(space: RecordSpace, id: String, size: PhotoSize): ByteArray?

    suspend fun hasPhoto(space: RecordSpace, id: String, size: PhotoSize): Boolean

    /**
     * Whether the image is here and can be read, by [PhotoRules.reads]. An empty or damaged one is
     * [hasPhoto] too, but has to be fetched again. Disk stores can avoid loading the bytes.
     */
    suspend fun readsPhoto(space: RecordSpace, id: String, size: PhotoSize): Boolean =
        photo(space, id, size)?.let { PhotoRules.reads(it) } == true

    /**
     * Keeps a photo's images, taken, picked or restored here. A null [thumbnail] leaves any
     * thumbnail already here as it is. With [queue] the photo goes on the upload list, keeping its
     * time when it is already there and renewing its mark. Without, only the images are kept, for a
     * record not written yet.
     */
    suspend fun putPhoto(space: RecordSpace, id: String, full: ByteArray, thumbnail: ByteArray?, queue: Boolean = true)

    /** Keeps one image fetched from the server. It doesn't go on the upload list. */
    suspend fun putFetchedPhoto(space: RecordSpace, id: String, size: PhotoSize, bytes: ByteArray)

    /** Frees both images and takes the photo off the upload list. */
    suspend fun removePhoto(space: RecordSpace, id: String)

    /**
     * Puts a photo that was put back on the upload list again, when one of its images is still here.
     * A thumbnail can be all there is of a photo, and then the server needs that. Inside
     * [duringRestore] the images written there count too.
     */
    suspend fun queuePhotoUpload(space: RecordSpace, id: String)

    /** Up to [max] entries of the photo upload list after the id [after], in id order. */
    suspend fun photoUploads(space: RecordSpace, after: String?, max: Int): List<MediaUpload>

    /** Takes these entries off the list, except those whose mark changed because they were queued again. */
    suspend fun unlistPhotoUploads(space: RecordSpace, uploads: Collection<MediaUpload>)

    /** Every photo id with a thumbnail here that can be read, for working out which still need one fetched. */
    suspend fun photosWithThumbnail(space: RecordSpace): Set<String>

    /** The file's bytes, or null when they aren't on this device. */
    suspend fun file(space: RecordSpace, id: String): ByteArray?

    suspend fun hasFile(space: RecordSpace, id: String): Boolean

    /** As [readsPhoto], for a file by [FileRules.reads]. */
    suspend fun readsFile(space: RecordSpace, id: String): Boolean =
        file(space, id)?.let { FileRules.reads(it) } == true

    /** Keeps a file's bytes, added or restored here, and puts it on the upload list. */
    suspend fun putFile(space: RecordSpace, id: String, bytes: ByteArray)

    /** Puts a file that was brought back on the upload list again, when its bytes are still here. */
    suspend fun queueFileUpload(space: RecordSpace, id: String)

    /** Keeps a file's bytes fetched from the server. They don't go on the upload list. */
    suspend fun putFetchedFile(space: RecordSpace, id: String, bytes: ByteArray)

    /** Frees the bytes and takes the file off the upload list. */
    suspend fun removeFile(space: RecordSpace, id: String)

    /** Up to [max] entries of the file upload list after the id [after], in id order. */
    suspend fun fileUploads(space: RecordSpace, after: String?, max: Int): List<MediaUpload>

    /** Takes these entries off the list, except those whose mark changed because they were queued again. */
    suspend fun unlistFileUploads(space: RecordSpace, uploads: Collection<MediaUpload>)

    /**
     * Puts every photo with an image here and every file with bytes here on its upload list,
     * for when sync starts over with a collection. Entries already listed keep their time and get a
     * new mark.
     */
    suspend fun queueAll(space: RecordSpace)

    /** Removes every image, file and list entry of the collection, for removing its data from the device. */
    suspend fun clear(space: RecordSpace)

    /** Every collection with an image or a file here. */
    suspend fun spaces(): Set<RecordSpace>

    /**
     * Frees what is left after the collection's records were removed. An image or file on an upload
     * list, or one [inUse] says has a record, was put here since and stays. The entries in [accepted]
     * go with their images, unless they were queued again.
     */
    suspend fun clearSent(
        space: RecordSpace, accepted: Set<WaitingItem> = emptySet(), inUse: suspend (RecordKey) -> Boolean,
    )

    /**
     * Runs [block] while no other caller of this store holds the lock for [space]. It isn't
     * reentrant, so [block] must not take it again; the store's own calls don't take it.
     */
    suspend fun <T> withSpaceLock(space: RecordSpace, block: suspend () -> T): T
}

/** Whether the photo is here in any size. */
suspend fun MediaStore.hasAnyPhoto(space: RecordSpace, id: String) = PhotoSize.entries.any { hasPhoto(space, id, it) }

/** One lock per collection, for [MediaStore.withSpaceLock]. */
class SpaceLocks {
    private val guard = Mutex()
    private val locks = mutableMapOf<RecordSpace, Mutex>()

    suspend fun <T> withLock(space: RecordSpace, block: suspend () -> T): T {
        require(space.owner == RecordOwner.Collection) { "Photos and files belong to a collection." }
        val lock = guard.withLock { locks.getOrPut(space) { Mutex() } }
        return lock.withLock { block() }
    }
}

/** Every [MediaStore] call takes a collection's space and a record id; anything else is a caller bug. */
fun checkMediaKey(space: RecordSpace, id: String) {
    require(space.owner == RecordOwner.Collection) { "Photos and files belong to a collection." }
    require(MEDIA_ID.matches(id)) { "A photo or file id is a lowercase GUID." }
}

private val MEDIA_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
