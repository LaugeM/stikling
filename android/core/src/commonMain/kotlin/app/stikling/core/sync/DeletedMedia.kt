package app.stikling.core.sync

import app.stikling.core.media.MediaStore
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import kotlinx.datetime.TimeZone
import kotlin.time.Instant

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
     * deleted file, which can't be put back. Records stay, and so does what belongs to a record with
     * a deletedAt that can't be read.
     */
    suspend fun freeDeleted(space: RecordSpace, cutoff: Instant) {
        val deletedBefore = { photo: RawRecord -> deletedAt(photo)?.let { it < cutoff } == true }
        val deleted = { file: RawRecord -> deletedAt(file) != null }
        for (photo in records.list(space, SyncKinds.PHOTOS)) {
            if (deletedBefore(photo)) freeIf(space, SyncKinds.PHOTOS, photo.key.id, deletedBefore)
        }
        for (file in records.list(space, SyncKinds.FILES)) {
            if (deleted(file)) freeIf(space, SyncKinds.FILES, file.key.id, deleted)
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
                if (kind == SyncKinds.PHOTOS) media.removePhoto(space, id) else media.removeFile(space, id)
                records.forgetMediaOnlyHere(listOf(RecordKey(space, kind, id)))
            }
        }
    }

    private fun deletedAt(record: RawRecord): Instant? = timestamp(record.data["deletedAt"].string, zone)
}
