package app.stikling.storage

import app.stikling.core.media.MediaStore
import app.stikling.core.media.MediaUpload
import app.stikling.core.media.SpaceLocks
import app.stikling.core.media.checkMediaKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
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
 * queued as epoch milliseconds and its mark, separated by a space. A file is written in `tmp`,
 * forced to disk and then moved into place, so it is never half written.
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
    private val spaceLocks = SpaceLocks()

    // Only copy paths the restore actually changes. Full images already on disk stay where they are.
    private val restoring = mutableMapOf<Path, MutableMap<Path, Path?>>()

    override suspend fun <T> duringRestore(space: RecordSpace, block: suspend () -> T): T {
        val dir = directory(space)
        val before = linkedMapOf<Path, Path?>()
        try {
            locked {
                prepareTmp()
                restoring[dir] = before
            }
            return block()
        } catch (failure: Throwable) {
            withContext(NonCancellable) {
                locked {
                    for ((path, copy) in before.entries.reversed()) {
                        if (copy == null) Files.deleteIfExists(path)
                        else Files.move(copy, path, ATOMIC_MOVE, REPLACE_EXISTING)
                    }
                }
            }
            throw failure
        } finally {
            withContext(NonCancellable) {
                locked {
                    restoring.remove(dir)
                    for (copy in before.values.filterNotNull()) {
                        // A leftover in tmp is cleared on the next start.
                        try { Files.deleteIfExists(copy) } catch (_: IOException) { }
                    }
                }
            }
        }
    }

    private fun rememberOriginal(path: Path) {
        val before = restoring[path.parent.parent] ?: return
        if (path in before) return
        before[path] = if (Files.notExists(path)) null else Files.copy(path, tmp.resolve(UUID.randomUUID().toString()))
    }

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
            // The full image last, so having it means the thumbnail was written too
            if (thumbnail != null) write(directory.photo(id, PhotoSize.Thumbnail), thumbnail)
            write(directory.photo(id, PhotoSize.Full), full)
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

    override suspend fun unlistPhotoUploads(space: RecordSpace, uploads: Collection<MediaUpload>) {
        directory(space)
        val entries = uploads.map { directory(space, it.id).photoUpload(it.id) to it.mark }
        locked { unlist(entries) }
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

    override suspend fun queueFileUpload(space: RecordSpace, id: String) {
        val directory = directory(space, id)
        locked {
            if (Files.exists(directory.file(id))) addEntry(directory.fileUpload(id))
        }
    }

    override suspend fun putFetchedFile(space: RecordSpace, id: String, bytes: ByteArray) {
        val path = directory(space, id).file(id)
        locked { write(path, bytes) }
    }

    override suspend fun removeFile(space: RecordSpace, id: String) {
        val directory = directory(space, id)
        locked {
            rememberOriginal(directory.file(id))
            rememberOriginal(directory.fileUpload(id))
            Files.deleteIfExists(directory.file(id))
            Files.deleteIfExists(directory.fileUpload(id))
        }
    }

    override suspend fun fileUploads(space: RecordSpace, after: String?, max: Int): List<MediaUpload> {
        val entries = directory(space).resolve(FILE_UPLOADS)
        return locked { page(entries, after, max) }
    }

    override suspend fun unlistFileUploads(space: RecordSpace, uploads: Collection<MediaUpload>) {
        directory(space)
        val entries = uploads.map { directory(space, it.id).fileUpload(it.id) to it.mark }
        locked { unlist(entries) }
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

    override suspend fun <T> withSpaceLock(space: RecordSpace, block: suspend () -> T): T {
        directory(space)
        return spaceLocks.withLock(space, block)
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

    private fun prepareTmp() {
        if (!tmpCleared) {
            // Whatever is here was left by a write that never finished.
            deleteTree(tmp)
            tmpCleared = true
        }
        Files.createDirectories(tmp)
    }

    /** Writes to a new file in `tmp`, then moves it over the target. Only called under the lock. */
    private fun write(target: Path, bytes: ByteArray) {
        prepareTmp()
        rememberOriginal(target)
        Files.createDirectories(target.parent)
        val temporary = tmp.resolve(UUID.randomUUID().toString())
        try {
            FileChannel.open(temporary, CREATE_NEW, WRITE).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                // On disk before the move, so a power cut can't leave an empty file in place.
                channel.force(true)
            }
            // tmp is in the same directory tree, so the move is always atomic where the app runs.
            // Anywhere it isn't, the write fails rather than leave a half moved file.
            Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
        forceDirectory(target.parent)
    }

    /**
     * Puts the move on disk too. Android and Linux allow forcing a directory; Windows refuses to open
     * one as a channel, and there it is skipped.
     */
    private fun forceDirectory(directory: Path) {
        try {
            FileChannel.open(directory, READ).use { it.force(true) }
        } catch (_: IOException) {
        }
    }

    /** Adds an upload entry with a new mark, keeping the time of one that is already there. */
    private fun addEntry(entry: Path) {
        val queuedAt = if (Files.exists(entry)) queuedAt(entry) else now()
        write(entry, "${queuedAt.toEpochMilliseconds()} ${UUID.randomUUID()}".encodeToByteArray())
    }

    /** Deletes each entry whose mark is still the given one. */
    private fun unlist(entries: List<Pair<Path, String>>) {
        for ((entry, mark) in entries) {
            if (entryText(entry)?.let(::markOf) == mark) Files.deleteIfExists(entry)
        }
    }

    private fun page(entries: Path, after: String?, max: Int): List<MediaUpload> = names(entries)
        .filter { after == null || it > after }
        .sorted()
        .take(max.coerceAtLeast(0))
        .mapNotNull { id ->
            val text = entryText(entries.resolve(id)) ?: return@mapNotNull null
            MediaUpload(id, queuedAtOf(text), markOf(text))
        }

    private fun entryText(entry: Path): String? = read(entry)?.decodeToString()

    private fun queuedAt(entry: Path): Instant = queuedAtOf(entryText(entry).orEmpty())

    // An entry that can't be read counts as queued long ago, with a mark of its text, so sync can
    // still take it off the list.
    private fun queuedAtOf(text: String): Instant =
        Instant.fromEpochMilliseconds(text.substringBefore(' ').toLongOrNull() ?: 0)

    private fun markOf(text: String): String = text.substringAfter(' ', text)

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
