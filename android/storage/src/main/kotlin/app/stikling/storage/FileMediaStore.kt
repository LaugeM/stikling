package app.stikling.storage

import app.stikling.core.media.MediaStore
import app.stikling.core.media.MediaUpload
import app.stikling.core.media.SpaceLocks
import app.stikling.core.media.checkMediaKey
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.RestoreBatch
import app.stikling.core.storage.WaitingItem
import app.stikling.core.sync.FileRules
import app.stikling.core.sync.MEDIA_START_BYTES
import app.stikling.core.sync.PhotoRules
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.SyncKinds
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.DirectoryIteratorException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The records of a restore committed, but moving its media into place failed. A restart finishes it. */
class RestoreCleanupException(cause: IOException) : IOException(cause)

/** An earlier restore's media is still being moved into place, so a new restore can't start yet. */
class EarlierRestoreUnfinishedException(cause: IOException) : IOException(cause)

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

    /** Thumbnails already seen to be readable, so a sync doesn't open every one of them each time. */
    private val readable = mutableSetOf<Path>()

    /** Bumped on every photo write, install, removal or clear so bitmap caches can skip disk stat on unchanged files. */
    private val photoRevisionCounter = AtomicLong(0L)

    /** Monotonic revision incremented whenever any photo file in this store may have been added, replaced or removed. */
    val photoRevision: Long get() = photoRevisionCounter.get()

    // Staged files live beside the collection, outside tmp. The database receipt determines
    // whether a fresh process installs them or discards them before allowing sync to run.
    private val restoring = mutableMapOf<Path, Staging>()
    private val committed = mutableMapOf<Path, Path>()

    suspend fun recoverRestores(store: RecordStore) {
        for (id in withContext(dispatcher) { names(root) }) {
            if (id == "tmp" || !DIRECTORY_NAME.matches(id)) continue
            val space = RecordSpace(RecordOwner.Collection, id)
            val dir = directory(space)
            withSpaceLock(space) {
                val batches = dir.resolve(RESTORE)
                val ids = locked { names(batches) }
                if (ids.isNotEmpty()) {
                    val receipt = store.committedRestore(space)
                    locked {
                        for (batch in ids) {
                            val staged = batches.resolve(batch)
                            if (batch == receipt) install(dir, staged) else deleteTree(staged)
                        }
                    }
                }
            }
        }
    }

    override suspend fun <T> duringRestore(space: RecordSpace, block: suspend (RestoreBatch?) -> T): T {
        val dir = directory(space)
        val batch = RestoreBatch(space, UUID.randomUUID().toString())
        val staged = dir.resolve(RESTORE).resolve(batch.id)
        val staging = Staging(staged)
        var saved = false
        try {
            try {
                locked { restoring[dir] = staging }
            } catch (e: RestoreCleanupException) {
                // Nothing of this restore has started. The earlier one has to finish first.
                throw EarlierRestoreUnfinishedException(e)
            }
            return block(batch).also {
                // A media-only caller has no SQLite commit to prepare for.
                if (!staging.ready) flushRestore(space)
                saved = true
            }
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    withContext(dispatcher) {
                        restoring.remove(dir)
                        if (saved) {
                            committed[dir] = staged
                            finishCommitted()
                        } else {
                            staging.close()
                            // A leftover is discarded on the next start, as no receipt names it.
                            try { deleteTree(staged) } catch (_: IOException) { }
                        }
                    }
                }
            }
        }
    }

    override suspend fun flushRestore(space: RecordSpace) = locked {
        checkNotNull(restoring[directory(space)]).finish()
    }

    // Only the receipt makes these private files visible. Keep the writing channels until
    // they are synced so a delayed write error aborts the restore. Bound the number open and
    // let the filesystem combine concurrent flushes. Each folder needs only one final sync.
    private inner class Staging(val path: Path) {
        private val channels = mutableListOf<FileChannel>()
        private val folders = mutableSetOf<Path>()
        var ready = false
            private set

        suspend fun write(target: Path, bytes: ByteArray) {
            check(!ready)
            if (folders.add(target.parent)) Files.createDirectories(target.parent)
            val channel = FileChannel.open(target, CREATE, TRUNCATE_EXISTING, WRITE)
            channels.add(channel)
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
            if (channels.size == 16) flush()
        }

        private suspend fun flush() {
            coroutineScope {
                for (channel in channels) launch { channel.force(true) }
            }
            for (channel in channels) channel.close()
            channels.clear()
        }

        suspend fun finish() {
            flush()
            for (folder in folders) syncDirectory(folder)
            // Persist each link from the batch up through the collection and media root.
            if (folders.isNotEmpty()) {
                var directory: Path? = path
                while (directory != null && directory.startsWith(root)) {
                    syncDirectory(directory)
                    directory = directory.parent
                }
            }
            ready = true
        }

        fun close() {
            for (channel in channels) try { channel.close() } catch (_: IOException) { }
        }
    }

    // Retry an interrupted install before another write can touch the same targets.
    private fun finishCommitted() {
        val remaining = committed.iterator()
        while (remaining.hasNext()) {
            val (dir, staged) = remaining.next()
            try {
                install(dir, staged)
            } catch (e: IOException) {
                throw RestoreCleanupException(e)
            }
            remaining.remove()
        }
    }

    // Moving consumes each staged file. Repeating the remaining moves and deletes is safe. A power
    // cut can take the folders of a collection that was new, so make them again, and the moves have
    // to be on disk before the staged files are removed.
    private fun install(dir: Path, staged: Path) {
        for (group in listOf(PHOTO_UPLOADS, FILE_UPLOADS, PHOTOS, FILES)) {
            val source = staged.resolve(group)
            val names = names(source)
            val folder = dir.resolve(group)
            if (names.isNotEmpty()) makeDirectories(folder)
            for (name in names) {
                val target = folder.resolve(name)
                readable.remove(target)
                Files.move(source.resolve(name), target, ATOMIC_MOVE, REPLACE_EXISTING)
            }
            if (group == PHOTOS && names.isNotEmpty()) photoRevisionCounter.incrementAndGet()
            forceDirectory(folder)
        }
        val removed = names(staged.resolve(DELETED_PHOTOS))
        if (removed.isNotEmpty()) {
            for (id in removed) deletePhoto(dir, id)
            forceDirectory(dir.resolve(PHOTOS))
            forceDirectory(dir.resolve(PHOTO_UPLOADS))
        }
        for (id in names(staged.resolve(DELETED))) {
            Files.deleteIfExists(dir.file(id))
            Files.deleteIfExists(dir.fileUpload(id))
        }
        deleteTree(staged)
    }

    override suspend fun photoBytes(space: RecordSpace, id: String, size: PhotoSize) =
        length(directory(space, id).photo(id, size))

    override suspend fun fileBytes(space: RecordSpace, id: String) = length(directory(space, id).file(id))

    private suspend fun length(path: Path): Long? = withContext(dispatcher) {
        try {
            Files.size(path)
        } catch (_: NoSuchFileException) {
            null
        }
    }

    /** The file where this photo size is kept on disk, whether or not it exists yet. */
    fun photoPath(space: RecordSpace, id: String, size: PhotoSize): Path = directory(space, id).photo(id, size)

    override suspend fun photo(space: RecordSpace, id: String, size: PhotoSize): ByteArray? {
        val path = directory(space, id).photo(id, size)
        return withContext(dispatcher) { read(path) }
    }

    override suspend fun hasPhoto(space: RecordSpace, id: String, size: PhotoSize): Boolean {
        val path = directory(space, id).photo(id, size)
        return withContext(dispatcher) { Files.exists(path) }
    }

    override suspend fun readsPhoto(space: RecordSpace, id: String, size: PhotoSize): Boolean {
        val path = directory(space, id).photo(id, size)
        return withContext(dispatcher) { reads(path, PhotoRules::reads) }
    }

    override suspend fun readsFile(space: RecordSpace, id: String): Boolean {
        val path = directory(space, id).file(id)
        return withContext(dispatcher) { reads(path, FileRules::reads) }
    }

    private fun reads(path: Path, check: (ByteArray, Long) -> Boolean): Boolean = try {
        val start = ByteBuffer.allocate(MEDIA_START_BYTES)
        val size = FileChannel.open(path, READ).use { channel ->
            while (start.hasRemaining() && channel.read(start) >= 0) { }
            channel.size()
        }
        check(start.array().copyOf(start.position()), size)
    } catch (_: IOException) {
        false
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
            val staged = restoring[directory]
            if (staged == null) deletePhoto(directory, id)
            else staged.write(staged.path.resolve(DELETED_PHOTOS).resolve(id), byteArrayOf())
        }
    }

    private fun deletePhoto(directory: Path, id: String) {
        Files.deleteIfExists(directory.photo(id, PhotoSize.Full))
        Files.deleteIfExists(directory.photo(id, PhotoSize.Thumbnail))
        Files.deleteIfExists(directory.photoUpload(id))
        photoRevisionCounter.incrementAndGet()
    }

    override suspend fun queuePhotoUpload(space: RecordSpace, id: String) {
        val directory = directory(space, id)
        locked {
            val here = listOfNotNull(directory, restoring[directory]?.path)
            if (here.any { dir -> PhotoSize.entries.any { Files.exists(dir.photo(id, it)) } }) {
                addEntry(directory.photoUpload(id))
            }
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
        return locked {
            idsEndingWith(photos, THUMBNAIL).filterTo(mutableSetOf()) { id ->
                val path = photos.resolve(id + THUMBNAIL)
                path in readable || reads(path, PhotoRules::reads).also { if (it) readable.add(path) }
            }
        }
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
            val staged = restoring[directory]
            if (staged != null) {
                staged.write(staged.path.resolve(DELETED).resolve(id), byteArrayOf())
            } else {
                Files.deleteIfExists(directory.file(id))
                Files.deleteIfExists(directory.fileUpload(id))
            }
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
            val photos = directory.resolve(PHOTOS)
            for (id in idsEndingWith(photos, FULL) + idsEndingWith(photos, THUMBNAIL)) addEntry(directory.photoUpload(id))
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
            photoRevisionCounter.incrementAndGet()
        }
    }

    override suspend fun spaces(): Set<RecordSpace> = locked {
        names(root).filter { it != "tmp" && DIRECTORY_NAME.matches(it) }
            .filter { id -> listOf(PHOTOS, FILES).any { names(root.resolve(id).resolve(it)).isNotEmpty() } }
            .map { RecordSpace(RecordOwner.Collection, it) }.toSet()
    }

    override suspend fun clearSent(
        space: RecordSpace, accepted: Set<WaitingItem>, inUse: suspend (RecordKey) -> Boolean,
    ) {
        val directory = directory(space)
        for ((kind, group, uploads) in listOf(
            Triple(SyncKinds.PHOTOS, PHOTOS, PHOTO_UPLOADS), Triple(SyncKinds.FILES, FILES, FILE_UPLOADS),
        )) {
            // The entries too, since the last try may have stopped between the bytes and the entry.
            val paths = locked {
                listOf(group, uploads).map(directory::resolve).flatMap { folder -> names(folder).map(folder::resolve) }
            }
            for ((id, those) in paths.groupBy { it.fileName.toString().removeSuffix(FULL).removeSuffix(THUMBNAIL) }) {
                val key = try {
                    RecordKey(space, kind, id)
                } catch (_: IllegalArgumentException) {
                    // No record can have this name, so nothing can show the file either.
                    locked { those.forEach(::deleteTree) }
                    continue
                }
                if (inUse(key)) continue
                locked {
                    val entry = directory.resolve(uploads).resolve(id)
                    val listed = entryText(entry)
                    if (listed == null || WaitingItem(key, markOf(listed)) in accepted) {
                        those.filter { it != entry }.forEach(Files::deleteIfExists)
                        Files.deleteIfExists(entry)
                        if (group == PHOTOS) photoRevisionCounter.incrementAndGet()
                    }
                }
            }
        }
        locked {
            // A write that never finished may have left an image here.
            deleteTree(tmp)
            if (directory !in restoring) deleteTree(directory.resolve(RESTORE))
            for (group in listOf(PHOTOS, FILES, PHOTO_UPLOADS, FILE_UPLOADS)) deleteEmpty(directory.resolve(group))
            deleteEmpty(directory)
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

    private suspend fun <T> locked(block: suspend () -> T): T = mutex.withLock {
        withContext(dispatcher) {
            finishCommitted()
            block()
        }
    }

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
        makeDirectories(tmp)
    }

    /** Only restores can write directly into private staging. Other writes move atomically from `tmp`. */
    private suspend fun write(path: Path, bytes: ByteArray) {
        // Create the destination directory now, so the commit only needs atomic moves.
        makeDirectories(path.parent)
        val staged = restoring[path.parent.parent]
        if (staged != null) {
            staged.write(staged.path.resolve(path.parent.fileName).resolve(path.fileName), bytes)
            return
        }
        prepareTmp()
        readable.remove(path)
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
            Files.move(temporary, path, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
        forceDirectory(path.parent)
        if (path.parent.fileName?.toString() == PHOTOS) photoRevisionCounter.incrementAndGet()
    }

    /**
     * Creates the missing folders down to [directory]. A new folder is an entry in its parent, so that
     * is put on disk too. Otherwise a power cut could take the folder with everything in it.
     */
    private fun makeDirectories(directory: Path) {
        if (Files.isDirectory(directory)) return
        val parent = directory.parent
        if (parent != null) makeDirectories(parent)
        Files.createDirectories(directory)
        if (parent != null) forceDirectory(parent)
    }

    /**
     * Puts the move on disk too. Android and Linux allow forcing a directory; Windows refuses to open
     * one as a channel, and there it is skipped.
     */
    private fun syncDirectory(directory: Path) {
        if (directory.fileSystem.separator == "/") FileChannel.open(directory, READ).use { it.force(true) }
    }

    private fun forceDirectory(directory: Path) {
        try {
            syncDirectory(directory)
        } catch (_: IOException) {
        }
    }

    /** Adds an upload entry with a new mark, keeping the time of one that is already there. */
    private suspend fun addEntry(entry: Path) {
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
    } catch (e: DirectoryIteratorException) {
        // The iterator can't throw a checked exception. Hand it on as the IOException it holds.
        throw checkNotNull(e.cause)
    }

    private fun idsEndingWith(directory: Path, suffix: String): Set<String> =
        names(directory).filter { it.endsWith(suffix) }.map { it.removeSuffix(suffix) }.toSet()

    private fun deleteEmpty(directory: Path) {
        if (names(directory).isEmpty()) Files.deleteIfExists(directory)
    }

    // Not Files.walk, which wraps a failure in an unchecked exception that callers don't expect.
    private fun deleteTree(directory: Path) {
        if (!Files.exists(directory)) return
        Files.walkFileTree(directory, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, failure: IOException?): FileVisitResult {
                if (failure != null) throw failure
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private companion object {
        const val RESTORE = "restore"
        const val DELETED_PHOTOS = "deleted-photos"
        const val DELETED = "deleted-files"
        const val PHOTOS = "photos"
        const val FILES = "files"
        const val PHOTO_UPLOADS = "photo-uploads"
        const val FILE_UPLOADS = "file-uploads"
        const val FULL = ".full"
        const val THUMBNAIL = ".thumb"
        val DIRECTORY_NAME = Regex("[0-9A-Za-z_-]{1,100}")
    }
}
