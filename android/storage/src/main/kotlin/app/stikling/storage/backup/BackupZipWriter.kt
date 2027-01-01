package app.stikling.storage.backup

import app.stikling.core.backup.BackupExport
import app.stikling.core.backup.BackupFile
import app.stikling.core.backup.BackupList
import app.stikling.core.backup.BackupLists
import app.stikling.core.backup.BackupPart
import app.stikling.core.backup.BackupParts
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeletedToAll
import app.stikling.core.storage.isDeletedByNameOnly
import app.stikling.core.storage.isDeletedToOne
import app.stikling.core.sync.FileRules
import app.stikling.core.sync.ImageFormat
import app.stikling.core.sync.PhotoRules
import app.stikling.core.sync.PhotoSize
import java.io.IOException
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.time.Instant
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.LocalDate

/**
 * What a backup made: the files it was written as, and how many photos and attached files had bytes
 * that weren't on this device or can't be read as an image or a file.
 */
data class BackupWriteResult(
    val fileNames: List<String>,
    val missingPhotos: Int,
    val missingFiles: Int,
    val missingThumbnails: Int = 0,
    val small: Boolean = false,
) {
    /**
     * False when a full-size photo, a thumbnail or a file is missing or damaged on this device, so the
     * backup can't bring everything back. [missingPhotos] counts photos without a full-size image.
     */
    val complete: Boolean get() = !small && missingPhotos == 0 && missingFiles == 0 && missingThumbnails == 0
}

/**
 * Writes a collection as the backup ZIP the web app writes: data.json first, then the images and
 * attached files under the same names.
 */
class BackupZipWriter(private val store: RecordStore, private val media: MediaStore) {

    /**
     * Writes the backup, as one ZIP file or several when the images and files would pass
     * [maxPartBytes]. Each file is asked for with [open] by its name, streamed to it and closed, so a
     * part is never held in memory. The writing blocks, so call this on an IO dispatcher.
     *
     * Unless [small] is set, every photo is saved full size with its thumbnail. When a full image or a file isn't on this
     * device or can't be read, [fetchFullPhoto] or [fetchFile] is called once to get it. One that still
     * can't be had is left out and counted, and its record stays in data.json. The two calls should return
     * normally in that case. A backup that isn't [BackupWriteResult.complete] must not be treated as
     * the last good one, as the web app doesn't.
     *
     * When the export throws, the file being written is closed unfinished, so it doesn't open as a
     * ZIP. Files already written stay, and the caller removes them.
     */
    suspend fun export(
        collection: RecordSpace,
        person: RecordSpace,
        exportedAt: Instant,
        day: LocalDate,
        open: (fileName: String) -> OutputStream,
        prefix: String = "stikling-backup",
        maxPartBytes: Long = BackupParts.MaxPartBytes,
        fetchFullPhoto: suspend (photoId: String) -> Unit = {},
        fetchFile: suspend (fileId: String) -> Unit = {},
        fetchThumbnail: suspend (photoId: String) -> Unit = {},
        maxZipBytes: Long = WEB_PICKER_LIMIT,
        small: Boolean = false,
        readable: ReadableBackup? = null,
    ): BackupWriteResult {
        val file = BackupExport.export(store, collection, person, exportedAt)
        val plan = if (small) BackupParts.plan(file, minOf(maxPartBytes, 75_000_000L)) { 40_000L }
            else BackupParts.plan(file, maxPartBytes)
        val data = file.json().encodeToByteArray()

        require(data.size <= 100 * 1024 * 1024)
        val missingPhotos = mutableSetOf<String>()
        val missingFiles = mutableSetOf<String>()
        val missingThumbnails = mutableSetOf<String>()
        val parts = mutableListOf<BackupPart>()

        // The web planner keeps a whole subject together, even above its 300 MB target. The
        // picker has a separate hard limit. Check actual bytes, including ZIP overhead, and
        // only subdivide a planned part when needed. A photo and its thumbnail stay together.
        val limit = minOf(maxZipBytes, WEB_PICKER_LIMIT)
        // Allow for deflate expansion, data.json headers, ZIP64 and the end directory.
        val overhead = data.size.toLong() + data.size / 100 + 1024
        require(overhead <= limit)
        for (part in plan.parts) {
            var bytes = overhead
            var photos = linkedSetOf<String>()
            var files = linkedSetOf<String>()
            fun close() {
                parts += BackupPart(parts.size + 1, emptySet(), emptySet(), photos, files)
                photos = linkedSetOf()
                files = linkedSetOf()
                bytes = overhead
            }
            fun reserve(size: Long) {
                require(size <= limit - overhead)
                if (bytes + size > limit) close()
                bytes += size
            }
            for (id in liveIds(file, BackupLists.photos, part.photoIds)) {
                currentCoroutineContext().ensureActive()
                suspend fun size(type: PhotoSize, fetch: suspend (String) -> Unit): Long? {
                    if (!media.readsPhoto(collection, id, type)) fetch(id)
                    return media.photoBytes(collection, id, type)
                }
                val full = if (small) null else size(PhotoSize.Full, fetchFullPhoto)
                val thumb = size(PhotoSize.Thumbnail, fetchThumbnail)
                // Allow for the inline copy of each thumbnail in index.html.
                reserve((full ?: 0) + (thumb ?: 0) * (if (readable == null) 1 else 3) + 2 * ENTRY_OVERHEAD)
                photos += id
            }
            for (id in liveIds(file, BackupLists.files, part.fileIds)) {
                currentCoroutineContext().ensureActive()
                if (!media.readsFile(collection, id)) fetchFile(id)
                val size = media.fileBytes(collection, id)
                reserve((size ?: 0) + ENTRY_OVERHEAD)
                files += id
            }
            close()
        }

        // Preserve any bytes when the two spellings disagree. Only a record that the
        // backup reader will restore as deleted can be complete without its bytes.
        val deletedPhotos = deletedOnRestore(file, BackupLists.photos)
        val deletedFiles = deletedOnRestore(file, BackupLists.files)
        val names = mutableListOf<String>()
        for (part in parts) {
            val name = BackupParts.fileName(prefix, day, part.number, parts.size)
            writeZip(open(name), limit) { zip ->
                zip.putData(data)
                for (id in part.photoIds) {
                    currentCoroutineContext().ensureActive()
                    // A restore skips bytes of no known format, so they are left out and count as
                    // missing. An image that was cut off goes in, since it can be the only one left.
                    val fullHere = if (small) null else media.photo(collection, id, PhotoSize.Full)
                    val full = fullHere?.takeIf { PhotoRules.formatOf(it) != null }
                    if (full != null) zip.putImage(id, thumbnail = false, full)
                    val fullReads = full != null && PhotoRules.reads(full)
                    val deleted = id in deletedPhotos
                    if (!small && !fullReads && !(deleted && fullHere == null)) missingPhotos += id
                    val thumbHere = media.photo(collection, id, PhotoSize.Thumbnail)
                    val thumb = thumbHere?.takeIf { PhotoRules.formatOf(it) != null }
                    if (thumb != null) zip.putImage(id, thumbnail = true, thumb)
                    if ((small || fullReads) && (thumb == null || !PhotoRules.reads(thumb)) && !(deleted && thumbHere == null)) {
                        missingThumbnails += id
                    }
                }
                for (id in part.fileIds) {
                    currentCoroutineContext().ensureActive()
                    val bytes = media.file(collection, id)
                    val format = bytes?.let(FileRules::formatOf)
                    if (bytes != null && format != null) zip.putStored(fileEntry(id, format), bytes)
                    val notMissed = bytes == null && id in deletedFiles
                    if ((bytes == null || !FileRules.reads(bytes)) && !notMissed) missingFiles += id
                }
                if (readable != null) {
                    zip.putNextEntry(ZipEntry("READ ME.txt"))
                    zip.write(readable.instructions.encodeToByteArray())
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("index.html"))
                    val writer = zip.bufferedWriter()
                    readable.write(writer, file, part, parts.size, small) { id ->
                        currentCoroutineContext().ensureActive()
                        media.photo(collection, id, PhotoSize.Thumbnail)
                    }
                    writer.flush()
                    zip.closeEntry()
                }
            }
            names += name
        }
        return BackupWriteResult(names, missingPhotos.size, missingFiles.size, missingThumbnails.size, small)
    }

    private companion object {
        const val WEB_PICKER_LIMIT = 512L * 1024 * 1024
        // Stored entries use short ASCII names. Includes both local and central headers.
        const val ENTRY_OVERHEAD = 512L
    }

    private fun deletedOnRestore(file: BackupFile, list: BackupList): Set<String> =
        file.records(list).filter { it.isDeletedToOne() && !it.isDeletedByNameOnly() }
            .mapTo(HashSet()) { it.mediaId }

    /** The part's records that aren't deleted, in data.json order. Each id once, as an entry name can't repeat. */
    private fun liveIds(file: BackupFile, list: BackupList, inPart: Set<String>): Set<String> =
        file.records(list)
            // Bytes are left out only when the web and sync both read the record as deleted
            .filter { !it.isDeletedToAll() }
            .map { it.mediaId }
            .filterTo(LinkedHashSet()) { it in inPart }

    /** Writes one ZIP file and closes it. It only gets its directory when [block] succeeds. */
    private inline fun writeZip(stream: OutputStream, limit: Long, block: (ZipOutputStream) -> Unit) {
        val target = Discardable(stream, limit)
        ZipOutputStream(target).use { zip ->
            var written = false
            try {
                block(zip)
                written = true
            } finally {
                // Closing the ZIP would otherwise finish it, and half a backup would read as a whole one.
                if (!written) target.discard = true
            }
        }
    }

    private fun ZipOutputStream.putData(data: ByteArray) {
        setLevel(Deflater.BEST_COMPRESSION)
        putNextEntry(ZipEntry(DATA_ENTRY).apply { method = ZipEntry.DEFLATED })
        write(data)
        closeEntry()
    }

    private fun ZipOutputStream.putImage(id: String, thumbnail: Boolean, bytes: ByteArray) {
        putStored(photoEntry(id, thumbnail, PhotoRules.formatOf(bytes) ?: ImageFormat.Jpeg), bytes)
    }

    /** Images, PDFs and the like are already compressed, so they go in as they are. */
    private fun ZipOutputStream.putStored(name: String, bytes: ByteArray) {
        val entry = ZipEntry(name)
        entry.method = ZipEntry.STORED
        entry.size = bytes.size.toLong()
        entry.compressedSize = bytes.size.toLong()
        entry.crc = CRC32().apply { update(bytes) }.value
        putNextEntry(entry)
        write(bytes)
        closeEntry()
    }

    /** Passes everything on to [out] until [discard] is set. Closing always closes [out]. */
    private class Discardable(private val out: OutputStream, private var remaining: Long) : OutputStream() {
        var discard = false

        // The size check above plans the parts. Also guard the actual stream if a file changes.
        private fun reserve(count: Int) {
            if (count > remaining) {
                discard = true
                throw IOException("Backup part exceeds the web picker limit")
            }
            remaining -= count
        }

        override fun write(b: Int) {
            if (discard) return
            reserve(1)
            out.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (discard) return
            reserve(len)
            out.write(b, off, len)
        }

        override fun flush() {
            if (!discard) out.flush()
        }

        override fun close() = out.close()
    }
}

/** The app supplies the translated page. Stream it so only one image is needed at a time. */
interface ReadableBackup {
    val instructions: String
    suspend fun write(
        out: java.io.Writer, file: BackupFile, part: BackupPart, count: Int, small: Boolean,
        thumbnail: suspend (String) -> ByteArray?,
    )
}
