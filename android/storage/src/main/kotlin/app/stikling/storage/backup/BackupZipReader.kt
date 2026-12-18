package app.stikling.storage.backup

import app.stikling.core.backup.BackupFile
import app.stikling.core.backup.BackupFormatException
import app.stikling.core.backup.BackupList
import app.stikling.core.backup.BackupLists
import app.stikling.core.backup.BackupRestore
import app.stikling.core.backup.MergeCounts
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.FileRules
import app.stikling.core.sync.ImageFormat
import app.stikling.core.sync.PhotoRules
import app.stikling.core.sync.PhotoSize
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlin.time.Instant
import kotlinx.datetime.TimeZone

/**
 * What a restore did. [photos] and [files] count the images and attached files put back because
 * they were missing here.
 */
data class ZipRestoreResult(val counts: MergeCounts, val photos: Int, val files: Int)

/**
 * Reads a backup ZIP, written by this app or the web app. It works on a file, so a picked document
 * is copied to the app's cache first. The reading blocks, so call it on an IO dispatcher.
 */
object BackupZipReader {

    // Read caps, so a damaged or hostile ZIP can't make the device read hundreds of MB into memory at once
    private const val DATA_MAX_BYTES = 100L * 1024 * 1024
    private const val PHOTO_MAX_BYTES = 32L * 1024 * 1024
    private const val FILE_MAX_BYTES = FileRules.MAX_FILE_BYTES + 1024L * 1024

    // The formats a restore looks for, in this order. Older backups only have .jpg photos.
    private val photoFormats = listOf(ImageFormat.WebP, ImageFormat.Jpeg)
    private val fileFormats = listOf(ImageFormat.Pdf, ImageFormat.WebP, ImageFormat.Jpeg)

    /** Reads data.json without changing anything, to describe the backup before restoring. */
    fun read(zip: File, zone: TimeZone): BackupFile = open(zip).use { readData(it, zone) }

    /**
     * Restores a backup. Anything already here is kept unless the backup has a newer version of it,
     * and things deleted here since the backup was made come back. Images and files missing here are
     * put back and listed to be sent to the server.
     *
     * Every entry it could read is checked before anything is written, so a damaged or oversized one
     * doesn't leave half a restore behind.
     *
     * The app runs this inside [app.stikling.core.sync.SyncEngine.exclusive], and it takes
     * [MediaStore.withSpaceLock] for the collection itself. Each part of a backup
     * in several files is restored on its own, as each holds all of data.json and the images of its
     * part.
     */
    suspend fun restore(
        zip: File,
        store: RecordStore,
        media: MediaStore,
        collection: RecordSpace,
        person: RecordSpace,
        now: Instant,
        zone: TimeZone,
    ): ZipRestoreResult = open(zip).use { archive ->
        val file = readData(archive, zone)
        val photoIds = liveNewest(file, BackupLists.photos, zone)
        val fileIds = liveNewest(file, BackupLists.files, zone)
        checkSizes(archive, photoIds, fileIds)
        media.withSpaceLock(collection) {
            restoreLocked(archive, file, photoIds, fileIds, store, media, collection, person, now, zone)
        }
    }

    // Under the collection's lock, so sync can't free the images of a photo this brings back
    private suspend fun restoreLocked(
        archive: ZipFile,
        file: BackupFile,
        photoIds: List<String>,
        fileIds: List<String>,
        store: RecordStore,
        media: MediaStore,
        collection: RecordSpace,
        person: RecordSpace,
        now: Instant,
        zone: TimeZone,
    ): ZipRestoreResult {
        val merged = BackupRestore.restore(store, file, collection, person, now, zone)
        freeDeletedFiles(file, store, media, collection)

        // Every photo in the backup gets its image back when it's missing here, not only the ones saved
        // just now. A restore that stopped halfway has already saved the records, so restoring again
        // would otherwise leave those photos blank.
        val broughtBack = merged.restoredPhotoIds.toSet()
        var photos = 0
        for (id in photoIds) {
            if (media.hasPhoto(collection, id, PhotoSize.Full)) {
                // A photo deleted here kept its bytes, while the server dropped its copy
                if (id in broughtBack) media.queuePhotoUpload(collection, id)
                if (!media.hasPhoto(collection, id, PhotoSize.Thumbnail)) {
                    archive.photo(id, thumbnail = true)
                        ?.takeIf { PhotoRules.formatOf(it) != null }
                        ?.let { media.putFetchedPhoto(collection, id, PhotoSize.Thumbnail, it) }
                }
                continue
            }
            val full = archive.photo(id, thumbnail = false) ?: continue
            // Only bytes the app can read as an image are stored, so a damaged entry isn't kept
            if (PhotoRules.formatOf(full) == null) continue
            val thumbnail = archive.photo(id, thumbnail = true)?.takeIf { PhotoRules.formatOf(it) != null }
            media.putPhoto(collection, id, full, thumbnail, queue = true)
            photos++
        }

        val filesBroughtBack = merged.restoredFileIds.toSet()
        var files = 0
        for (id in fileIds) {
            if (media.hasFile(collection, id)) {
                if (id in filesBroughtBack) media.queueFileUpload(collection, id)
                continue
            }
            val bytes = archive.file(id) ?: continue
            if (FileRules.formatOf(bytes) == null) continue
            media.putFile(collection, id, bytes)
            files++
        }

        return ZipRestoreResult(merged.counts, photos, files)
    }

    private fun open(zip: File): ZipFile = undamaged { ZipFile(zip) }

    private fun readData(archive: ZipFile, zone: TimeZone): BackupFile {
        val bytes = archive.bytes(DATA_ENTRY, DATA_MAX_BYTES)
            ?: throw BackupFormatException("This doesn't look like a Stikling backup: data.json is missing.")
        return BackupFile.read(bytes.decodeToString(), zone)
    }

    /** The ids a restore puts bytes back for: by the newest copy of each record, those that aren't deleted. */
    private fun liveNewest(file: BackupFile, list: BackupList, zone: TimeZone): List<String> =
        file.newest(list, zone).filter { !it.isDeleted }.map { it.mediaId }

    // The size the ZIP gives for an entry can't be trusted to be too small, so an entry that claims
    // to fit is also read through, without keeping it
    private fun checkSizes(archive: ZipFile, photoIds: List<String>, fileIds: List<String>) {
        for (id in photoIds) {
            for (thumbnail in listOf(false, true)) {
                for (format in photoFormats) archive.check(photoEntry(id, thumbnail, format), PHOTO_MAX_BYTES)
            }
        }
        for (id in fileIds) {
            for (format in fileFormats) archive.check(fileEntry(id, format), FILE_MAX_BYTES)
        }
    }

    /** A file the merge wrote deleted frees its bytes, as db.js does when such a record is written. */
    private suspend fun freeDeletedFiles(file: BackupFile, store: RecordStore, media: MediaStore, collection: RecordSpace) {
        val ids = file.records(BackupLists.files).map { it.mediaId }.distinct()
        for (record in store.findMany(collection, BackupLists.files.kind.name, ids)) {
            if (record.data.isDeleted) media.removeFile(collection, record.key.id)
        }
    }

    private fun ZipFile.photo(id: String, thumbnail: Boolean): ByteArray? =
        photoFormats.firstNotNullOfOrNull { bytes(photoEntry(id, thumbnail, it), PHOTO_MAX_BYTES) }

    private fun ZipFile.file(id: String): ByteArray? =
        fileFormats.firstNotNullOfOrNull { bytes(fileEntry(id, it), FILE_MAX_BYTES) }

    private fun ZipFile.bytes(name: String, maxBytes: Long): ByteArray? {
        val entry = getEntry(name) ?: return null
        val out = ByteArrayOutputStream()
        readThrough(entry, maxBytes) { chunk, count -> out.write(chunk, 0, count) }
        return out.toByteArray()
    }

    private fun ZipFile.check(name: String, maxBytes: Long) {
        val entry = getEntry(name) ?: return
        readThrough(entry, maxBytes) { _, _ -> }
    }

    /** Reads at most [maxBytes] of the entry, so a ZIP that claims to be small but isn't can't fill the memory. */
    private inline fun ZipFile.readThrough(entry: ZipEntry, maxBytes: Long, take: (ByteArray, Int) -> Unit) {
        if (entry.size > maxBytes) throw tooBig(entry)
        undamaged {
            getInputStream(entry).use { stream ->
                val chunk = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val count = stream.read(chunk)
                    if (count < 0) break
                    total += count
                    if (total > maxBytes) throw tooBig(entry)
                    take(chunk, count)
                }
            }
        }
    }

    private fun tooBig(entry: ZipEntry) =
        BackupFormatException("The backup holds something too big to restore: ${entry.name}.")

    private inline fun <T> undamaged(block: () -> T): T = try {
        block()
    } catch (_: ZipException) {
        throw damaged()
    } catch (_: EOFException) {
        throw damaged()
    }

    private fun damaged() =
        BackupFormatException("This doesn't look like a Stikling backup: the ZIP file can't be read.")
}
