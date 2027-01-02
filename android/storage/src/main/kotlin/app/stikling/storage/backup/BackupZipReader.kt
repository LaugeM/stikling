package app.stikling.storage.backup

import app.stikling.core.backup.BackupFile
import app.stikling.core.backup.BackupFormatException
import app.stikling.core.backup.BackupList
import app.stikling.core.backup.BackupLists
import app.stikling.core.backup.BackupRestore
import app.stikling.core.backup.MergeCounts
import app.stikling.core.backup.RestoreResult
import app.stikling.core.backup.space
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeletedToAll
import app.stikling.core.storage.select
import app.stikling.core.storage.webField
import app.stikling.core.sync.FileRules
import app.stikling.core.sync.ImageFormat
import app.stikling.core.sync.PhotoRules
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.timestamp
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlin.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

class IncompleteBackup : Exception()

/**
 * What a restore did. [photos] and [files] count the images and attached files put back because
 * they were missing or damaged here. A photo that only got its thumbnail back counts too.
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
     * Each part holds the same data.json. Merge it once and restore all selected media together.
     */
    suspend fun restore(
        zip: File,
        store: RecordStore,
        media: MediaStore,
        collection: RecordSpace,
        person: RecordSpace,
        now: Instant,
        zone: TimeZone,
    ) = restore(listOf(zip), store, media, collection, person, now, zone)

    // The web writes the part number and count in the filename only. A provider may add
    // a duplicate suffix such as " (1)" or return a temporary name after a failed export.
    // Only these marks say parts are missing. A backup can lack full-size photos or files on purpose,
    // like the web's small backup with thumbnails only, so an absent entry never makes it incomplete.
    private val marker = Regex("""-part-([0-9]+)-of-([0-9]+)""", RegexOption.IGNORE_CASE)

    fun checkPartNames(names: List<String>) {
        // A stopped folder save can leave a whole ZIP with only one part's images. Older
        // provisional names have just a random id, with no part number to check.
        if (names.any { it.endsWith(".partial", ignoreCase = true) }) throw IncompleteBackup()
        val marks = names.mapNotNull { marker.find(it) }
        if (marks.isEmpty()) return
        val numbers = mutableSetOf<Int>()
        if (marks.size != names.size) throw IncompleteBackup()
        for (match in marks) {
            val part = match.groupValues[1].toIntOrNull() ?: throw IncompleteBackup()
            val count = match.groupValues[2].toIntOrNull()
            if (count != names.size || part !in 1..names.size || !numbers.add(part)) throw IncompleteBackup()
        }
    }

    /** Read the selected parts before showing the confirmation. Never mix two backups. */
    fun read(parts: List<File>, zone: TimeZone): BackupFile {
        checkPartNames(parts.map { it.name })
        val first = read(parts.first(), zone)
        for (part in parts.drop(1)) {
            val other = read(part, zone)
            if (other.exportedAt != first.exportedAt || other.lists != first.lists || other.unknown != first.unknown) {
                throw BackupFormatException("The selected files belong to different backups.")
            }
        }
        return first
    }

    /** A safety copy must restore every stored key and all live media. An incoming backup
     * can legitimately contain just thumbnails or omit attachments. */
    suspend fun verify(
        parts: List<File>, store: RecordStore, collection: RecordSpace, person: RecordSpace, zone: TimeZone,
    ) {
        val file = read(parts, zone)
        for (list in BackupLists.all) {
            // The ZIP reader folds case; sync uses the exact names. Only a safety
            // copy has to preserve both views (db.js checkRestoreRows).
            val stored = store.select(list.space(collection, person), list.kind.name) {
                val row = it.data
                if (!sameSafetyDate(row["updatedAt"], row.webField("updatedAt")) ||
                    !sameSafetyDate(row["deletedAt"] ?: JsonNull, row.webField("deletedAt") ?: JsonNull)
                ) throw IncompleteBackup()
                it.key.id to row.isDeletedToAll()
            }
            if (file.records(list).map { it.mediaId to it.isDeleted } != stored) throw IncompleteBackup()
        }
        val photos = liveNewest(file, BackupLists.photos, zone)
        val files = liveNewest(file, BackupLists.files, zone)
        val entries = mutableSetOf<String>()
        for (part in parts) {
            currentCoroutineContext().ensureActive()
            open(part).use { archive ->
                checkSizes(archive, photos, files)
                archive.entries().asSequence().filter { !it.isDirectory && it.size > 0 }.mapTo(entries) { it.name }
            }
        }
        for (id in photos) {
            for (thumbnail in listOf(false, true)) {
                if (photoFormats.none { photoEntry(id, thumbnail, it) in entries }) throw IncompleteBackup()
            }
        }
        for (id in files) {
            if (fileFormats.none { fileEntry(id, it) in entries }) throw IncompleteBackup()
        }
    }

    private val dateWithOffset = Regex("""(.+?:[0-9]{2})(?:\.([0-9]+))?(Z|[+-][0-9]{2}:[0-9]{2})""")

    // As in db.js moment: two different spellings must identify a zoned
    // instant. Compare all seven .NET fractional digits, not milliseconds.
    private fun sameSafetyDate(exact: JsonElement?, last: JsonElement?): Boolean {
        if (exact === last || exact is JsonPrimitive && exact == last) return true
        fun moment(value: JsonElement?): Instant? {
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            val (seconds, fraction, offset) = dateWithOffset.matchEntire(text)?.destructured ?: return null
            val digits = if (fraction.isEmpty()) "" else "." + fraction.take(7)
            return timestamp(seconds + digits + offset, TimeZone.UTC)
        }
        val at = moment(exact) ?: return false
        return at == moment(last)
    }

    suspend fun restore(
        parts: List<File>,
        store: RecordStore,
        media: MediaStore,
        collection: RecordSpace,
        person: RecordSpace,
        now: Instant,
        zone: TimeZone,
        checkActive: () -> Unit = {},
    ): ZipRestoreResult {
        checkActive()
        val file = read(parts, zone)
        val photoIds = liveNewest(file, BackupLists.photos, zone)
        val fileIds = liveNewest(file, BackupLists.files, zone)
        return media.withSpaceLock(collection) {
            val plan = BackupRestore.plan(store, file, collection, person, now, zone)
            media.duringRestore(collection) { batch ->
                // ZIP parts repeat the records. The original and thumbnail of one photo may
                // arrive in different parts, in either order; it is still one recovered photo.
                val photos = mutableSetOf<String>()
                var files = 0
                for (part in parts) {
                    currentCoroutineContext().ensureActive()
                    checkActive()
                    open(part).use { archive ->
                        checkSizes(archive, photoIds, fileIds)
                        files += restoreMedia(archive, plan.result, photoIds, fileIds, media, collection, photos)
                    }
                }
                for (record in plan.records) {
                    if (record.key.kind == BackupLists.files.kind.name && record.data.isDeleted) {
                        media.removeFile(collection, record.key.id)
                    }
                }
                media.flushRestore(collection)
                // Cancellation after a successful SQLite commit must never roll back just the media.
                val caller = currentCoroutineContext()
                // An edit may already have read the old record. Let it finish, then
                // check the snapshot inside the transaction before replacing anything.
                store.withPullLock {
                    caller.ensureActive()
                    withContext(NonCancellable) {
                        plan.commit(store, batch) {
                            caller.ensureActive()
                            checkActive()
                        }
                    }
                }
                ZipRestoreResult(plan.result.counts, photos.size, files)
            }
        }
    }

    private suspend fun restoreMedia(
        archive: ZipFile,
        merged: RestoreResult,
        photoIds: List<String>,
        fileIds: List<String>,
        media: MediaStore,
        collection: RecordSpace,
        recoveredPhotos: MutableSet<String>,
    ): Int {
        // Every photo in the backup gets its image back when it's missing here, not only the ones saved
        // just now. A restore that stopped halfway has already saved the records, so restoring again
        // would otherwise leave those photos blank.
        val broughtBack = merged.restoredPhotoIds.toSet()
        for (id in photoIds) {
            currentCoroutineContext().ensureActive()
            if (media.readsPhoto(collection, id, PhotoSize.Full)) {
                // The full image can already be here when a small backup (or a later part) supplies
                // the one missing thumbnail. Count that recovery and queue it just like a full image.
                val recovered = restoreThumbnail(archive, media, collection, id)
                if (recovered) recoveredPhotos += id
                if (recovered || id in broughtBack) media.queuePhotoUpload(collection, id)
                continue
            }
            // Only bytes the app can read as an image are stored, so a damaged entry isn't kept
            val full = archive.photo(id, thumbnail = false)?.takeIf { PhotoRules.formatOf(it) != null }
            if (full == null) {
                // A backup can hold only the thumbnail, and that may be the only copy left. It goes to
                // the server too, as on the web, or the other devices would never show the photo. One
                // that an earlier restore put here without sending it is listed now.
                val thumbnail = archive.photo(id, thumbnail = true)?.takeIf { PhotoRules.formatOf(it) != null }
                if (thumbnail != null && !media.readsPhoto(collection, id, PhotoSize.Thumbnail)) {
                    media.putFetchedPhoto(collection, id, PhotoSize.Thumbnail, thumbnail)
                    recoveredPhotos += id
                }
                if (thumbnail != null || id in broughtBack) media.queuePhotoUpload(collection, id)
                continue
            }
            // One here that reads stays, since the backup's can be cut off
            val thumbnail = if (media.readsPhoto(collection, id, PhotoSize.Thumbnail)) null
            else archive.photo(id, thumbnail = true)?.takeIf { PhotoRules.formatOf(it) != null }
            media.putPhoto(collection, id, full, thumbnail, queue = true)
            recoveredPhotos += id
        }

        val filesBroughtBack = merged.restoredFileIds.toSet()
        var files = 0
        for (id in fileIds) {
            currentCoroutineContext().ensureActive()
            if (media.readsFile(collection, id)) {
                if (id in filesBroughtBack) media.queueFileUpload(collection, id)
                continue
            }
            val bytes = archive.file(id) ?: continue
            if (FileRules.formatOf(bytes) == null) continue
            media.putFile(collection, id, bytes)
            files++
        }

        return files
    }

    private suspend fun restoreThumbnail(archive: ZipFile, media: MediaStore, collection: RecordSpace, id: String): Boolean {
        if (media.readsPhoto(collection, id, PhotoSize.Thumbnail)) return false
        val thumbnail = archive.photo(id, thumbnail = true)?.takeIf { PhotoRules.formatOf(it) != null } ?: return false
        media.putFetchedPhoto(collection, id, PhotoSize.Thumbnail, thumbnail)
        return true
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
                val crc = CRC32()
                var total = 0L
                while (true) {
                    val count = stream.read(chunk)
                    if (count < 0) break
                    total += count
                    if (total > maxBytes) throw tooBig(entry)
                    crc.update(chunk, 0, count)
                    take(chunk, count)
                }
                if (total != entry.size || crc.value != entry.crc) throw damaged()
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
