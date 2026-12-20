package app.stikling.core.backup

import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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

class RestorePlan(
    val result: RestoreResult,
    val records: List<RawRecord>,
    private val originals: Map<RecordKey, RawRecord?>,
) {
    suspend fun commit(store: RecordStore, checkActive: () -> Unit = {}) =
        store.saveRestore(records, originals, checkActive)
}

/** Restores a backup onto the device, kind by kind, with the decisions [BackupMerge] makes. */
object BackupRestore {
    /**
     * Merges the file's records into the device: what's here is kept unless the file holds a newer
     * version of it, and what was deleted here since the file was made comes back.
     *
     * The app runs this inside [app.stikling.core.sync.SyncEngine.exclusive] with editing blocked.
     *
     * Each local kind is read once. [now] is when the restore happens, which the records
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
        val plan = plan(store, file, collection, person, now, zone)
        plan.commit(store)
        return plan.result
    }

    /** Decide everything first so the ZIP reader can put media in place before committing. */
    suspend fun plan(
        store: RecordStore,
        file: BackupFile,
        collection: RecordSpace,
        person: RecordSpace,
        now: Instant,
        zone: TimeZone,
    ): RestorePlan {
        require(collection.owner == RecordOwner.Collection)
        require(person.owner == RecordOwner.Person)

        val changes = mutableListOf<RawRecord>()
        val originals = mutableMapOf<RecordKey, RawRecord?>()
        val lists = BackupLists.all.associateWith { file.records(it) }.toMutableMap()
        // Future collection kinds travel as arrays beside the known lists. Ignore unrelated metadata.
        for ((name, value) in file.unknown) {
            if (value !is JsonArray || value.none { it is JsonObject && "id" in it }) continue
            require(name.isNotBlank() && BackupLists.all.none { it.kind.name == name })
            lists[BackupList(RecordKind(name), name)] = value.map {
                it as? JsonObject ?: throw BackupFormatException("Invalid backup record")
            }
        }

        var counts = MergeCounts(0, 0, 0, 0)
        var photos = emptyList<String>()
        var files = emptyList<String>()

        for ((list, records) in lists) {
            if (records.isEmpty()) continue
            val space = list.space(collection, person)
            val incoming = records.map { data ->
                backupStamp(data, zone)
                val record = RawRecord.read(space, list.kind.name, data.toString())
                if ("updatedAt" in data) record else withUpdatedAt(record, EARLIEST_TEXT)
            }
            val existing = store.list(space, list.kind.name).associateBy { it.key }
            val merged = BackupMerge.merge(
                existing = existing.values,
                incoming = incoming,
                now = now,
                stampOf = { mergeStamp(it, zone) },
                withUpdatedAt = { record, at -> withUpdatedAt(record, RecordStamp.text(at)) },
            )
            changes += merged.toSave
            for (record in merged.toSave) originals[record.key] = existing[record.key]
            counts += merged.counts
            if (list == BackupLists.photos) photos = merged.restoredIds
            if (list == BackupLists.files) files = merged.restoredIds
        }

        return RestorePlan(RestoreResult(counts, photos, files), changes, originals)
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
