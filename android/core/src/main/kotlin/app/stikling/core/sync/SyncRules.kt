package app.stikling.core.sync

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** Record decisions for one collection and one record kind, as in Stikling.Core.Sync. */
object SyncRules {
    const val BATCH_SIZE = 500
    const val MAX_RECORD_LENGTH = 100_000
    val maxAhead = 1.days
    val keptWhenDeleted = listOf("id", "createdAt", "updatedAt", "deletedAt")
    val mergeableKinds = listOf("places", "sellers")

    /** Compare two versions of the same record, including tombstones. An exact tie keeps current. */
    fun replaces(incoming: String, current: String): Boolean {
        val candidate = version(incoming) ?: return false
        val existing = version(current) ?: return false
        return candidate.replaces(existing)
    }

    /** Decide whether one pulled copy replaces the local one, after grouping by kind and id. */
    fun shouldApplyPull(incoming: String, current: String?): Boolean {
        val candidate = version(incoming) ?: return false
        val existing = current?.let(::version) ?: return true
        val next = candidate.stamp
        val here = existing.stamp
        if (next.id != here.id) return false

        // Keep the full copy for Put back when the server echoes the same stripped deletion.
        if (next.deletedAt != null && next.deletedAt == here.deletedAt && next.updatedAt == here.updatedAt) {
            return false
        }
        return candidate.replaces(existing)
    }

    /** The server's refusal text, not a localised UI message. */
    fun problem(raw: String, now: Instant): String? {
        val stamp = RecordStamp.read(raw) ?: return "A record needs to be an object with an id and an updatedAt."
        if (raw.elementText().length > MAX_RECORD_LENGTH) {
            return "A record can be at most $MAX_RECORD_LENGTH characters of JSON."
        }
        if (stamp.updatedAt > now + maxAhead) {
            return "The record was changed in the future. Check the date and time on the device."
        }
        return null
    }

    /** The server projection only. Never replace a local copy with this when deleting it. */
    fun asStored(kind: String, raw: String): String {
        val record = version(raw) ?: return raw.elementText()
        if (record.stamp.deletedAt == null ||
            (kind in mergeableKinds && record.data.hasValue("mergedIntoId"))
        ) {
            return raw.elementText()
        }
        val projection = buildJsonObject {
            for (name in keptWhenDeleted) {
                if (record.data.hasValue(name)) put(name, record.data.getValue(name))
            }
        }
        return projectedJson(projection)
    }

    private fun String.elementText() = trim(' ', '\n', '\r', '\t')

    private fun version(raw: String): Version? {
        val data = raw.recordObject() ?: return null
        return Version(RecordStamp.read(data) ?: return null, data)
    }

    private class Version(val stamp: RecordStamp, val data: JsonObject) {
        fun replaces(other: Version): Boolean =
            if (stamp.updatedAt != other.stamp.updatedAt) stamp.updatedAt > other.stamp.updatedAt
            else canonical(data) > canonical(other.data)
    }
}
