package app.stikling.core.backup

import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.RestoreBatch
import app.stikling.core.storage.select
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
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

class RestorePlan(
    val result: RestoreResult,
    val records: List<RawRecord>,
    private val originals: Map<RecordKey, RawRecord?>,
) {
    suspend fun commit(store: RecordStore, batch: RestoreBatch? = null, checkActive: () -> Unit = {}) =
        store.saveRestore(records, originals, batch, checkActive)
}

/** Restores a backup onto the device, kind by kind, with the decisions [BackupMerge] makes. */
object BackupRestore {
    /**
     * Merges the file's records into the device: what's here is kept unless the file holds a newer
     * version of it, and what was deleted here since the file was made comes back.
     *
     * The app excludes sync while restoring.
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
        var counts = MergeCounts(0, 0, 0, 0)
        var photos = emptyList<String>()
        var files = emptyList<String>()

        for (list in BackupLists.all) {
            val records = file.records(list)
            if (records.isEmpty()) continue
            val space = list.space(collection, person)
            val incoming = records.map { data ->
                backupStamp(data, zone)
                val record = RawRecord.read(space, list.kind.name, data.toString(), data)
                if ("updatedAt" in data) record.textOnly() else withUpdatedAt(record, EARLIEST_TEXT)
            }
            val existing = store.select(space, list.kind.name) { it.textOnly() }.associateBy { it.key }
            val merged = BackupMerge.merge(
                existing = existing.values,
                incoming = incoming,
                now = now,
                stampOf = { mergeStamp(it, zone) },
                inferredWins = when (list.kind.name) {
                    "sellers", "pots" -> { a, b -> SyncRules.replaces(a.json, b.json, zone) }
                    else -> null
                },
                // Only a resurrection must beat both clocks. Ordinary newer/older decisions
                // still use the last field spelling read by the web's typed merger.
                localSyncUpdate = { record -> RecordStamp.read(record.data, zone)?.updatedAt },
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
        // The snapshot used by web restore reads the typed deletion, then also applies a
        // valid exact sync tombstone. Its rowForMerge protects the physical record id.
        val removed = timestamp(data.webField("deletedAt").string, zone)
            ?: RecordStamp.read(data, zone)?.takeIf { it.id == record.key.id }?.deletedAt
        return RecordStamp(record.key.id, timestamp(data.webField("updatedAt").string, zone) ?: EARLIEST, removed)
    }

    private fun withUpdatedAt(record: RawRecord, value: String): RawRecord = record.editToSave(
        listOf(JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), JsonPrimitive(value))),
    ).textOnly()
}
