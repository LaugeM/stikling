package app.stikling.core.sync

import app.stikling.core.media.MediaStore
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.webField
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Instant
import kotlinx.datetime.TimeZone

/**
 * Frees the images and files of deleted records. It only needs what is on the device, so it also
 * works with no sign-in.
 *
 * They are freed under [MediaStore.withSpaceLock], after reading the record again, so Put back and
 * a backup restore, which write the record under the same lock, never lose the only copy of an image.
 */
class DeletedMedia(
    private val records: RecordStore,
    private val media: MediaStore,
    private val zone: TimeZone,
) {
    /**
     * The start-up sweep: frees the images of photos deleted before [cutoff] and the bytes of every
     * deleted file, which can't be put back. Records stay, and so does what belongs to a record, or
     * a deletedAt, that can't be read. One that fails doesn't keep the others: the first failure is
     * thrown when they have all been tried.
     */
    suspend fun freeDeleted(space: RecordSpace, cutoff: Instant) {
        val deletedBefore = { photo: RawRecord -> deletedAt(photo)?.let { it < cutoff } == true }
        val deleted = { file: RawRecord -> deletedAt(file) != null }
        var failure: Exception? = null
        suspend fun tried(work: suspend () -> Unit) {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (failure == null) failure = e
            }
        }
        for ((kind, isDeleted) in listOf(SyncKinds.PHOTOS to deletedBefore, SyncKinds.FILES to deleted)) tried {
            // Without the list only an entry whose image is gone already is missed
            var queued = emptySet<String>()
            tried { queued = queued(space, kind) }
            for (record in records.listReadable(space, kind)) {
                val id = record.key.id
                // The records stay, so most of them were freed at an earlier start
                if (isDeleted(record)) tried { if (id in queued || isHere(space, kind, id)) freeIf(space, kind, id, isDeleted) }
            }
        }
        failure?.let { throw it }
    }

    private suspend fun isHere(space: RecordSpace, kind: String, id: String) =
        if (kind == SyncKinds.FILES) media.hasFile(space, id)
        else media.hasPhoto(space, id, PhotoSize.Full) || media.hasPhoto(space, id, PhotoSize.Thumbnail)

    /** What is on the upload list, since a stop can leave an entry whose image is freed. */
    private suspend fun queued(space: RecordSpace, kind: String): Set<String> {
        val ids = mutableSetOf<String>()
        var after: String? = null
        while (true) {
            val page = if (kind == SyncKinds.PHOTOS) media.photoUploads(space, after, PAGE) else media.fileUploads(space, after, PAGE)
            if (page.isEmpty()) return ids
            ids += page.map { it.id }
            after = page.last().id
        }
    }

    /**
     * Frees a photo's images or a file's bytes when its record, read again under the collection's
     * lock, still answers [stillDeleted]. A record that is gone counts as deleted.
     */
    internal suspend fun freeIf(space: RecordSpace, kind: String, id: String, stillDeleted: (RawRecord) -> Boolean) {
        media.withSpaceLock(space) {
            val record = records.findMany(space, kind, listOf(id)).singleOrNull()
            if (record == null || stillDeleted(record)) {
                // The note goes first, since a stop in between is only put right while the image is here
                records.forgetMediaOnlyHere(listOf(RecordKey(space, kind, id)))
                if (kind == SyncKinds.PHOTOS) media.removePhoto(space, id) else media.removeFile(space, id)
            }
        }
    }

    /**
     * When the record was deleted, or null when sync, which reads the exact name, or the web, which reads the last
     * spelling, sees it as not deleted. Of two days it is the later, so nothing is freed before both say so.
     */
    private fun deletedAt(record: RawRecord): Instant? {
        val sync = timestamp(record.data["deletedAt"].string, zone) ?: return null
        val web = timestamp(record.data.webField("deletedAt").string, zone) ?: return null
        return maxOf(sync, web)
    }

    private companion object {
        const val PAGE = 500
    }
}
