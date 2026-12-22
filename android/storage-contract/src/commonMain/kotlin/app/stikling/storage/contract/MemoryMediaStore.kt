package app.stikling.storage.contract

import app.stikling.core.media.MediaStore
import app.stikling.core.media.MediaUpload
import app.stikling.core.media.SpaceLocks
import app.stikling.core.media.checkMediaKey
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RestoreBatch
import app.stikling.core.storage.WaitingItem
import app.stikling.core.sync.PhotoRules
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.SyncKinds
import kotlin.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A [MediaStore] held in memory, for tests and for the web spike; it never persists anything.
 * [now] gives the time of a new upload entry. Arrays are copied on the way in and out.
 */
class MemoryMediaStore(private val now: () -> Instant) : MediaStore {

    private data class Key(val space: RecordSpace, val id: String)

    private data class Entry(val queuedAt: Instant, val mark: String)

    private val mutex = Mutex()
    private val fullImages = mutableMapOf<Key, ByteArray>()
    private val thumbnails = mutableMapOf<Key, ByteArray>()
    private val files = mutableMapOf<Key, ByteArray>()
    private val photoList = mutableMapOf<Key, Entry>()
    private val fileList = mutableMapOf<Key, Entry>()
    private var marks = 0L
    private val spaceLocks = SpaceLocks()

    override suspend fun <T> duringRestore(space: RecordSpace, block: suspend (RestoreBatch?) -> T): T {
        fun <V> snapshot(map: MutableMap<Key, V>): () -> Unit {
            val original = map.filterKeys { it.space == space }
            return {
                map.keys.removeAll { it.space == space }
                map.putAll(original)
            }
        }
        val undo = mutex.withLock {
            listOf(snapshot(fullImages), snapshot(thumbnails), snapshot(files), snapshot(photoList), snapshot(fileList))
        }
        return try {
            block(null)
        } catch (failure: Throwable) {
            withContext(NonCancellable) { mutex.withLock { undo.forEach { it() } } }
            throw failure
        }
    }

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
            if (thumbnail != null) thumbnails[key] = thumbnail.copyOf()
            fullImages[key] = full.copyOf()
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
            if (key in fullImages || key in thumbnails) photoList.add(key)
        }
    }

    override suspend fun photoUploads(space: RecordSpace, after: String?, max: Int): List<MediaUpload> {
        checkSpace(space)
        return mutex.withLock { photoList.page(space, after, max) }
    }

    override suspend fun unlistPhotoUploads(space: RecordSpace, uploads: Collection<MediaUpload>) {
        val keys = keys(space, uploads)
        mutex.withLock { photoList.unlist(keys) }
    }

    override suspend fun photosWithThumbnail(space: RecordSpace): Set<String> {
        checkSpace(space)
        return mutex.withLock { thumbnails.filter { it.key.space == space && PhotoRules.reads(it.value) }.map { it.key.id }.toSet() }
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

    override suspend fun queueFileUpload(space: RecordSpace, id: String) {
        val key = key(space, id)
        mutex.withLock {
            if (key in files) fileList.add(key)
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

    override suspend fun unlistFileUploads(space: RecordSpace, uploads: Collection<MediaUpload>) {
        val keys = keys(space, uploads)
        mutex.withLock { fileList.unlist(keys) }
    }

    override suspend fun queueAll(space: RecordSpace) {
        checkSpace(space)
        mutex.withLock {
            (fullImages.keys + thumbnails.keys).filter { it.space == space }.forEach { photoList.add(it) }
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

    override suspend fun spaces(): Set<RecordSpace> = mutex.withLock {
        (fullImages.keys + thumbnails.keys + files.keys).map { it.space }.toSet()
    }

    override suspend fun clearSent(
        space: RecordSpace, accepted: Set<WaitingItem>, inUse: suspend (RecordKey) -> Boolean,
    ) {
        checkSpace(space)
        suspend fun clear(kind: String, list: MutableMap<Key, Entry>, vararg bytes: MutableMap<Key, ByteArray>) {
            val all = mutex.withLock { (bytes.flatMap { it.keys } + list.keys).filter { it.space == space }.distinct() }
            for (key in all) {
                val record = RecordKey(space, kind, key.id)
                if (inUse(record)) continue
                mutex.withLock {
                    val entry = list[key]
                    if (entry == null || WaitingItem(record, entry.mark) in accepted) {
                        bytes.forEach { it.remove(key) }
                        list.remove(key)
                    }
                }
            }
        }
        clear(SyncKinds.PHOTOS, photoList, fullImages, thumbnails)
        clear(SyncKinds.FILES, fileList, files)
    }

    override suspend fun <T> withSpaceLock(space: RecordSpace, block: suspend () -> T): T =
        spaceLocks.withLock(space, block)

    private fun images(size: PhotoSize): MutableMap<Key, ByteArray> = when (size) {
        PhotoSize.Full -> fullImages
        PhotoSize.Thumbnail -> thumbnails
    }

    /** Adds an upload entry with a new mark, keeping the time of one that is already there. */
    private fun MutableMap<Key, Entry>.add(key: Key) {
        this[key] = Entry(this[key]?.queuedAt ?: now(), (++marks).toString())
    }

    private fun MutableMap<Key, Entry>.unlist(keys: List<Pair<Key, String>>) {
        for ((key, mark) in keys) if (this[key]?.mark == mark) remove(key)
    }

    private fun Map<Key, Entry>.page(space: RecordSpace, after: String?, max: Int): List<MediaUpload> =
        entries
            .filter { it.key.space == space && (after == null || it.key.id > after) }
            .sortedBy { it.key.id }
            .take(max.coerceAtLeast(0))
            .map { MediaUpload(it.key.id, it.value.queuedAt, it.value.mark) }

    private fun key(space: RecordSpace, id: String): Key {
        checkMediaKey(space, id)
        return Key(space, id)
    }

    private fun keys(space: RecordSpace, uploads: Collection<MediaUpload>): List<Pair<Key, String>> {
        checkSpace(space)
        return uploads.map { key(space, it.id) to it.mark }
    }

    private fun checkSpace(space: RecordSpace) {
        require(space.owner == RecordOwner.Collection) { "Photos and files belong to a collection." }
    }
}
