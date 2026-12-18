package app.stikling.core.backup

import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive

/**
 * What a restore did, for the line shown afterwards.
 *
 * [restoredPhotoIds] and [restoredFileIds] are the records the restore brought back here, whose
 * images and bytes are put in place from the ZIP afterwards.
 */
data class RestoreResult(
    val counts: MergeCounts,
    val restoredPhotoIds: List<String>,
    val restoredFileIds: List<String>,
)

/** Restores a backup onto the device, kind by kind, with the decisions [BackupMerge] makes. */
object BackupRestore {
    /**
     * Merges the file's records into the device: what's here is kept unless the file holds a newer
     * version of it, and what was deleted here since the file was made comes back.
     *
     * The app runs this inside [app.stikling.core.sync.SyncEngine.exclusive] with editing blocked.
     *
     * Each local kind is read once, merged, and written in one call, so a restore writes a kind as a
     * whole rather than record by record. [now] is when the restore happens, which the records
     * brought back are stamped with. [zone] reads a date or a timestamp that has no offset.
     */
    suspend fun restore(
        store: RecordStore,
        file: BackupFile,
        collection: RecordSpace,
        person: RecordSpace,
        now: Instant,
        zone: TimeZone,
    ): RestoreResult {
        require(collection.owner == RecordOwner.Collection)
        require(person.owner == RecordOwner.Person)

        // A caller can also build a BackupFile directly. Check every list before the first write.
        for (list in BackupLists.all) {
            for (record in file.records(list)) backupStamp(record, zone)
        }

        var counts = MergeCounts(0, 0, 0, 0)
        var photos = emptyList<String>()
        var files = emptyList<String>()

        for (list in BackupLists.all) {
            val space = list.space(collection, person)
            val incoming = file.records(list).map { data ->
                val record = RawRecord.read(space, list.kind.name, data.toString())
                if ("updatedAt" in data) record else withUpdatedAt(record, EARLIEST_TEXT)
            }
            val merged = BackupMerge.merge(
                existing = store.list(space, list.kind.name),
                incoming = incoming,
                now = now,
                stampOf = { mergeStamp(it, zone) },
                withUpdatedAt = { record, at -> withUpdatedAt(record, RecordStamp.text(at)) },
            )
            if (merged.toSave.isNotEmpty()) store.saveLocal(merged.toSave)
            counts += merged.counts
            if (list == BackupLists.photos) photos = merged.restoredIds
            if (list == BackupLists.files) files = merged.restoredIds
        }

        return RestoreResult(counts, photos, files)
    }

    // Incoming dates were checked above. A broken local date must not stop a restore.
    private fun mergeStamp(record: RawRecord, zone: TimeZone): RecordStamp {
        val data = record.data
        return RecordStamp(
            record.key.id,
            timestamp(data["updatedAt"].string, zone) ?: EARLIEST,
            timestamp(data["deletedAt"].string, zone),
        )
    }

    private fun withUpdatedAt(record: RawRecord, value: String): RawRecord = record.edit(
        listOf(JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), JsonPrimitive(value))),
    )
}
