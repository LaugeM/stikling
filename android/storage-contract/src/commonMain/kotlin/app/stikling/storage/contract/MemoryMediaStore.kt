package app.stikling.storage.contract

import app.stikling.core.media.MediaStore
import app.stikling.core.media.MediaUpload
import app.stikling.core.media.checkMediaKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import kotlin.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A [MediaStore] held in memory, for tests and for the web spike; it never persists anything.
 * [now] gives the time of a new upload entry. Arrays are copied on the way in and out.
 */
class MemoryMediaStore(private val now: () -> Instant) : MediaStore {

    private data class Key(val space: RecordSpace, val id: String)

    private val mutex = Mutex()
    private val fullImages = mutableMapOf<Key, ByteArray>()
    private val thumbnails = mutableMapOf<Key, ByteArray>()
    private val files = mutableMapOf<Key, ByteArray>()
    private val photoList = mutableMapOf<Key, Instant>()
    private val fileList = mutableMapOf<Key, Instant>()

    override suspend fun photo(space: RecordSpace, id: String, size: PhotoSize): ByteArray? {
        val key = key(space, id)
        return mutex.withLock { images(size)[key]?.copyOf() }
    }

    override suspend fun hasPhoto(space: RecordSpace, id: String, size: PhotoSize): Boolean {
        val key = key(space, id)
        return mutex.withLock { key in images(size) }
    }

    override suspend fun putPhoto(
        space: RecordSpace,
        id: String,
        full: ByteArray,
        thumbnail: ByteArray?,
        queue: Boolean,
    ) {
        val key = key(space, id)
        mutex.withLock {
            if (queue) photoList.add(key)
            fullImages[key] = full.copyOf()
            if (thumbnail != null) thumbnails[key] = thumbnail.copyOf()
        }
    }

    override suspend fun putFetchedPhoto(space: RecordSpace, id: String, size: PhotoSize, bytes: ByteArray) {
        val key = key(space, id)
        mutex.withLock { images(size)[key] = bytes.copyOf() }
    }

    override suspend fun removePhoto(space: RecordSpace, id: String) {
        val key = key(space, id)
        mutex.withLock {
            fullImages.remove(key)
            thumbnails.remove(key)
            photoList.remove(key)
        }
    }

    override suspend fun queuePhotoUpload(space: RecordSpace, id: String) {
        val key = key(space, id)
        mutex.withLock {
            if (key in fullImages) photoList.add(key)
        }
    }

    override suspend fun photoUploads(space: RecordSpace, after: String?, max: Int): List<MediaUpload> {
        checkSpace(space)
        return mutex.withLock { photoList.page(space, after, max) }
    }

    override suspend fun unlistPhotoUploads(space: RecordSpace, ids: Collection<String>) {
        val keys = keys(space, ids)
        mutex.withLock { keys.forEach { photoList.remove(it) } }
    }

    override suspend fun photosWithThumbnail(space: RecordSpace): Set<String> {
        checkSpace(space)
        return mutex.withLock { thumbnails.keys.filter { it.space == space }.map { it.id }.toSet() }
    }

    override suspend fun file(space: RecordSpace, id: String): ByteArray? {
        val key = key(space, id)
        return mutex.withLock { files[key]?.copyOf() }
    }

    override suspend fun hasFile(space: RecordSpace, id: String): Boolean {
        val key = key(space, id)
        return mutex.withLock { key in files }
    }

    override suspend fun putFile(space: RecordSpace, id: String, bytes: ByteArray) {
        val key = key(space, id)
        mutex.withLock {
            fileList.add(key)
            files[key] = bytes.copyOf()
        }
    }

    override suspend fun putFetchedFile(space: RecordSpace, id: String, bytes: ByteArray) {
        val key = key(space, id)
        mutex.withLock { files[key] = bytes.copyOf() }
    }

    override suspend fun removeFile(space: RecordSpace, id: String) {
        val key = key(space, id)
        mutex.withLock {
            files.remove(key)
            fileList.remove(key)
        }
    }

    override suspend fun fileUploads(space: RecordSpace, after: String?, max: Int): List<MediaUpload> {
        checkSpace(space)
        return mutex.withLock { fileList.page(space, after, max) }
    }

    override suspend fun unlistFileUploads(space: RecordSpace, ids: Collection<String>) {
        val keys = keys(space, ids)
        mutex.withLock { keys.forEach { fileList.remove(it) } }
    }

    override suspend fun queueAll(space: RecordSpace) {
        checkSpace(space)
        mutex.withLock {
            fullImages.keys.filter { it.space == space }.forEach { photoList.add(it) }
            files.keys.filter { it.space == space }.forEach { fileList.add(it) }
        }
    }

    override suspend fun clear(space: RecordSpace) {
        checkSpace(space)
        mutex.withLock {
            for (map in listOf(fullImages, thumbnails, files)) map.keys.removeAll { it.space == space }
            for (map in listOf(photoList, fileList)) map.keys.removeAll { it.space == space }
        }
    }

    private fun images(size: PhotoSize): MutableMap<Key, ByteArray> = when (size) {
        PhotoSize.Full -> fullImages
        PhotoSize.Thumbnail -> thumbnails
    }

    /** Adds an upload entry, leaving one that is already there with its time. */
    private fun MutableMap<Key, Instant>.add(key: Key) {
        if (key !in this) this[key] = now()
    }

    private fun Map<Key, Instant>.page(space: RecordSpace, after: String?, max: Int): List<MediaUpload> =
        entries
            .filter { it.key.space == space && (after == null || it.key.id > after) }
            .sortedBy { it.key.id }
            .take(max.coerceAtLeast(0))
            .map { MediaUpload(it.key.id, it.value) }

    private fun key(space: RecordSpace, id: String): Key {
        checkMediaKey(space, id)
        return Key(space, id)
    }

    private fun keys(space: RecordSpace, ids: Collection<String>): List<Key> {
        checkSpace(space)
        return ids.map { key(space, it) }
    }

    private fun checkSpace(space: RecordSpace) {
        require(space.owner == RecordOwner.Collection) { "Photos and files belong to a collection." }
    }
}
