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
import app.stikling.core.sync.FileRules
import app.stikling.core.sync.ImageFormat
import app.stikling.core.sync.PhotoRules
import app.stikling.core.sync.PhotoSize
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.time.Instant
import kotlinx.datetime.LocalDate

/**
 * What a backup made: the files it was written as, and how many photos and attached files had bytes
 * that weren't on this device.
 */
data class BackupWriteResult(val fileNames: List<String>, val missingPhotos: Int, val missingFiles: Int) {
    /** False when an image or file wasn't on this device, so the backup can't bring everything back. */
    val complete: Boolean get() = missingPhotos == 0 && missingFiles == 0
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
     * Every photo is saved full size with its thumbnail. When a full image or a file isn't on this
     * device, [fetchFullPhoto] or [fetchFile] is called once to get it. One that still can't be had
     * is left out and counted, and its record stays in data.json. The two calls should return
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
    ): BackupWriteResult {
        val file = BackupExport.export(store, collection, person, exportedAt)
        val plan = BackupParts.plan(file, maxPartBytes)
        val data = file.json().encodeToByteArray()

        val names = mutableListOf<String>()
        val missingPhotos = mutableSetOf<String>()
        val missingFiles = mutableSetOf<String>()
        for (part in plan.parts) {
            val name = BackupParts.fileName(prefix, day, part.number, plan.count)
            writeZip(open(name)) { zip ->
                zip.putData(data)
                writePhotos(zip, collection, file, part, missingPhotos, fetchFullPhoto, fetchThumbnail)
                writeFiles(zip, collection, file, part, missingFiles, fetchFile)
            }
            names += name
        }
        return BackupWriteResult(names, missingPhotos.size, missingFiles.size)
    }

    private suspend fun writePhotos(
        zip: ZipOutputStream,
        collection: RecordSpace,
        file: BackupFile,
        part: BackupPart,
        missing: MutableSet<String>,
        fetchFullPhoto: suspend (String) -> Unit,
        fetchThumbnail: suspend (String) -> Unit,
    ) {
        for (id in liveIds(file, BackupLists.photos, part.photoIds)) {
            var full = media.photo(collection, id, PhotoSize.Full)
            if (full == null) {
                fetchFullPhoto(id)
                full = media.photo(collection, id, PhotoSize.Full)
            }
            if (full == null) missing += id else zip.putImage(id, thumbnail = false, full)

            var thumbnail = media.photo(collection, id, PhotoSize.Thumbnail)
            if (thumbnail == null) {
                fetchThumbnail(id)
                thumbnail = media.photo(collection, id, PhotoSize.Thumbnail)
            }
            if (thumbnail == null) missing += id else zip.putImage(id, thumbnail = true, thumbnail)
        }
    }

    private suspend fun writeFiles(
        zip: ZipOutputStream,
        collection: RecordSpace,
        file: BackupFile,
        part: BackupPart,
        missing: MutableSet<String>,
        fetchFile: suspend (String) -> Unit,
    ) {
        for (id in liveIds(file, BackupLists.files, part.fileIds)) {
            var bytes = media.file(collection, id)
            if (bytes == null) {
                fetchFile(id)
                bytes = media.file(collection, id)
            }
            if (bytes == null) {
                missing += id
            } else {
                zip.putStored(fileEntry(id, FileRules.formatOf(bytes) ?: ImageFormat.Jpeg), bytes)
            }
        }
    }

    /** The part's records that aren't deleted, in data.json order. Each id once, as an entry name can't repeat. */
    private fun liveIds(file: BackupFile, list: BackupList, inPart: Set<String>): Set<String> =
        file.records(list)
            .filter { !it.isDeleted }
            .map { it.mediaId }
            .filterTo(LinkedHashSet()) { it in inPart }

    /** Writes one ZIP file and closes it. It only gets its directory when [block] succeeds. */
    private inline fun writeZip(stream: OutputStream, block: (ZipOutputStream) -> Unit) {
        val target = Discardable(stream)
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
    private class Discardable(private val out: OutputStream) : OutputStream() {
        var discard = false

        override fun write(b: Int) {
            if (!discard) out.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (!discard) out.write(b, off, len)
        }

        override fun flush() {
            if (!discard) out.flush()
        }

        override fun close() = out.close()
    }
}
