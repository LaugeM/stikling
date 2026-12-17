package app.stikling.storage

import app.stikling.core.media.MediaStore
import app.stikling.core.media.MediaUpload
import app.stikling.core.media.checkMediaKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A [MediaStore] kept as files under [root], which the app puts in its private files directory.
 * All IO runs on [dispatcher], and [now] gives the time of a new upload entry. Use one instance
 * for a root.
 *
 * Each collection has a directory named by its id, with `photos/<id>.full`, `photos/<id>.thumb`,
 * `files/<id>` and an entry per id in `photo-uploads` and `file-uploads`, holding when it was
 * queued as epoch milliseconds. A file is written in `tmp` and then moved into place, so it is
 * never half written.
 *
 * Changes and lists take turns. Reading one image or file doesn't wait for them.
 */
class FileMediaStore(
    private val root: Path,
    private val dispatcher: CoroutineDispatcher,
    private val now: () -> Instant = { Clock.System.now() },
) : MediaStore {

    private val mutex = Mutex()
    private val tmp = root.resolve("tmp")
    private var tmpCleared = false

    override suspend fun photo(space: RecordSpace, id: String, size: PhotoSize): ByteArray? {
        val path = directory(space, id).photo(id, size)
        return withContext(dispatcher) { read(path) }
    }

    override suspend fun hasPhoto(space: RecordSpace, id: String, size: PhotoSize): Boolean {
        val path = directory(space, id).photo(id, size)
        return withContext(dispatcher) { Files.exists(path) }
    }

    override suspend fun putPhoto(
        space: RecordSpace,
        id: String,
        full: ByteArray,
        thumbnail: ByteArray?,
        queue: Boolean,
    ) {
        val directory = directory(space, id)
        locked {
            if (queue) addEntry(directory.photoUpload(id))
            write(directory.photo(id, PhotoSize.Full), full)
            if (thumbnail != null) write(directory.photo(id, PhotoSize.Thumbnail), thumbnail)
        }
    }

    override suspend fun putFetchedPhoto(space: RecordSpace, id: String, size: PhotoSize, bytes: ByteArray) {
        val path = directory(space, id).photo(id, size)
        locked { write(path, bytes) }
    }

    override suspend fun removePhoto(space: RecordSpace, id: String) {
        val directory = directory(space, id)
        locked {
            Files.deleteIfExists(directory.photo(id, PhotoSize.Full))
            Files.deleteIfExists(directory.photo(id, PhotoSize.Thumbnail))
            Files.deleteIfExists(directory.photoUpload(id))
        }
    }

    override suspend fun queuePhotoUpload(space: RecordSpace, id: String) {
        val directory = directory(space, id)
        locked {
            if (Files.exists(directory.photo(id, PhotoSize.Full))) addEntry(directory.photoUpload(id))
        }
    }

    override suspend fun photoUploads(space: RecordSpace, after: String?, max: Int): List<MediaUpload> {
        val entries = directory(space).resolve(PHOTO_UPLOADS)
        return locked { page(entries, after, max) }
    }

    override suspend fun unlistPhotoUploads(space: RecordSpace, ids: Collection<String>) {
        directory(space)
        val entries = ids.map { directory(space, it).photoUpload(it) }
        locked { entries.forEach { Files.deleteIfExists(it) } }
    }

    override suspend fun photosWithThumbnail(space: RecordSpace): Set<String> {
        val photos = directory(space).resolve(PHOTOS)
        return locked { idsEndingWith(photos, THUMBNAIL) }
    }

    override suspend fun file(space: RecordSpace, id: String): ByteArray? {
        val path = directory(space, id).file(id)
        return withContext(dispatcher) { read(path) }
    }

    override suspend fun hasFile(space: RecordSpace, id: String): Boolean {
        val path = directory(space, id).file(id)
        return withContext(dispatcher) { Files.exists(path) }
    }

    override suspend fun putFile(space: RecordSpace, id: String, bytes: ByteArray) {
        val directory = directory(space, id)
        locked {
            addEntry(directory.fileUpload(id))
            write(directory.file(id), bytes)
        }
    }

    override suspend fun putFetchedFile(space: RecordSpace, id: String, bytes: ByteArray) {
        val path = directory(space, id).file(id)
        locked { write(path, bytes) }
    }

    override suspend fun removeFile(space: RecordSpace, id: String) {
        val directory = directory(space, id)
        locked {
            Files.deleteIfExists(directory.file(id))
            Files.deleteIfExists(directory.fileUpload(id))
        }
    }

    override suspend fun fileUploads(space: RecordSpace, after: String?, max: Int): List<MediaUpload> {
        val entries = directory(space).resolve(FILE_UPLOADS)
        return locked { page(entries, after, max) }
    }

    override suspend fun unlistFileUploads(space: RecordSpace, ids: Collection<String>) {
        directory(space)
        val entries = ids.map { directory(space, it).fileUpload(it) }
        locked { entries.forEach { Files.deleteIfExists(it) } }
    }

    override suspend fun queueAll(space: RecordSpace) {
        val directory = directory(space)
        locked {
            for (id in idsEndingWith(directory.resolve(PHOTOS), FULL)) addEntry(directory.photoUpload(id))
            for (id in names(directory.resolve(FILES))) addEntry(directory.fileUpload(id))
        }
    }

    override suspend fun clear(space: RecordSpace) {
        val directory = directory(space)
        locked {
            // The bytes go before the lists, as in the other removals.
            deleteTree(directory.resolve(PHOTOS))
            deleteTree(directory.resolve(FILES))
            deleteTree(directory)
        }
    }

    /** The collection's directory. Its id becomes a file name, so only plain characters pass. */
    private fun directory(space: RecordSpace): Path {
        require(space.owner == RecordOwner.Collection) { "Photos and files belong to a collection." }
        require(DIRECTORY_NAME.matches(space.id) && !space.id.equals("tmp", ignoreCase = true)) {
            "A collection id names a directory, so it can't be this one."
        }
        return root.resolve(space.id)
    }

    private fun directory(space: RecordSpace, id: String): Path {
        checkMediaKey(space, id)
        return directory(space)
    }

    private fun Path.photo(id: String, size: PhotoSize): Path = resolve(PHOTOS).resolve(
        id + when (size) {
            PhotoSize.Full -> FULL
            PhotoSize.Thumbnail -> THUMBNAIL
        },
    )

    private fun Path.file(id: String): Path = resolve(FILES).resolve(id)

    private fun Path.photoUpload(id: String): Path = resolve(PHOTO_UPLOADS).resolve(id)

    private fun Path.fileUpload(id: String): Path = resolve(FILE_UPLOADS).resolve(id)

    private suspend fun <T> locked(block: () -> T): T = mutex.withLock { withContext(dispatcher) { block() } }

    private fun read(path: Path): ByteArray? = try {
        Files.readAllBytes(path)
    } catch (_: NoSuchFileException) {
        null
    }

    /** Writes to a new file in `tmp`, then moves it over the target. Only called under the lock. */
    private fun write(target: Path, bytes: ByteArray) {
        if (!tmpCleared) {
            // Whatever is here was left by a write that never finished.
            deleteTree(tmp)
            tmpCleared = true
        }
        Files.createDirectories(tmp)
        Files.createDirectories(target.parent)
        val temporary = tmp.resolve(UUID.randomUUID().toString())
        try {
            FileChannel.open(temporary, CREATE_NEW, WRITE).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                // On disk before the move, so a power cut can't leave an empty file in place.
                channel.force(true)
            }
            try {
                Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, target, REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    /** Adds an upload entry, leaving one that is already there with its time. */
    private fun addEntry(entry: Path) {
        if (!Files.exists(entry)) write(entry, now().toEpochMilliseconds().toString().encodeToByteArray())
    }

    private fun page(entries: Path, after: String?, max: Int): List<MediaUpload> = names(entries)
        .filter { after == null || it > after }
        .sorted()
        .take(max.coerceAtLeast(0))
        .map { MediaUpload(it, queuedAt(entries.resolve(it))) }

    private fun queuedAt(entry: Path): Instant {
        val text = Files.readAllBytes(entry).decodeToString()
        return Instant.fromEpochMilliseconds(text.toLongOrNull() ?: 0)
    }

    private fun names(directory: Path): List<String> = try {
        Files.newDirectoryStream(directory).use { paths -> paths.map { it.fileName.toString() } }
    } catch (_: NoSuchFileException) {
        emptyList()
    }

    private fun idsEndingWith(directory: Path, suffix: String): Set<String> =
        names(directory).filter { it.endsWith(suffix) }.map { it.removeSuffix(suffix) }.toSet()

    private fun deleteTree(directory: Path) {
        if (!Files.exists(directory)) return
        Files.walk(directory).use { paths ->
            paths.sorted(reverseOrder()).forEach { Files.delete(it) }
        }
    }

    private companion object {
        const val PHOTOS = "photos"
        const val FILES = "files"
        const val PHOTO_UPLOADS = "photo-uploads"
        const val FILE_UPLOADS = "file-uploads"
        const val FULL = ".full"
        const val THUMBNAIL = ".thumb"
        val DIRECTORY_NAME = Regex("[0-9A-Za-z_-]{1,100}")
    }
}
