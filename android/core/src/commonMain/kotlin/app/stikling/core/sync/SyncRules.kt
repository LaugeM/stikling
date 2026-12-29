package app.stikling.core.sync

import app.stikling.core.model.DotNetText
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isWebField
import app.stikling.core.storage.webField
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Instant

/**
 * Record decisions for one collection and one record kind, as in Stikling.Core.Sync.
 * The time zone reads timestamps without an offset, as in [RecordStamp].
 */
object SyncRules {
    const val BATCH_SIZE = 500
    const val MAX_RECORD_LENGTH = 100_000
    // A name inferred from text must lose to any edit, including one still waiting to upload.
    val adoptedAt = Instant.fromEpochSeconds(0)
    val maxAhead = 1.days
    val keptWhenDeleted = listOf("id", "createdAt", "updatedAt", "deletedAt")
    val mergeableKinds = listOf("places", "sellers")

    /** The kinds that keep their name too when deleted, since what was logged with them goes by it. */
    val namedWhenDeletedKinds = listOf("ownCareKinds", "ownMeasureKinds")

    /** The longest name a deleted record keeps. A longer one is dropped, not cut. */
    const val MAX_KEPT_NAME_LENGTH = 60

    /** A local edit advances one tick when the clock here is behind. A stamp the server would turn down is corrected. */
    fun nextUpdatedAt(previous: Instant, now: Instant): Instant {
        val clock = Instant.fromEpochSeconds(now.epochSeconds, now.nanosecondsOfSecond / 100 * 100)
        if (clock > previous || previous - clock > maxAhead) return clock
        return previous + 100.nanoseconds
    }

    /** Compare two versions of the same record, including tombstones. An exact tie keeps current. */
    fun replaces(incoming: String, current: String, zone: TimeZone): Boolean {
        val candidate = version(incoming, zone) ?: return false
        val existing = version(current, zone) ?: return false
        return candidate.replaces(existing)
    }

    /** Decide whether one pulled copy replaces the local one, after grouping by kind and id. */
    fun shouldApplyPull(incoming: String, current: String?, zone: TimeZone): Boolean {
        return shouldApplyPull(version(incoming, zone) ?: return false, current, zone)
    }

    internal fun shouldApplyPull(candidate: SyncVersion, current: String?, zone: TimeZone): Boolean {
        val existing = current?.let { version(it, zone) } ?: return true
        val next = candidate.stamp
        val here = existing.stamp
        if (next.id != here.id) return false

        // Keep the full copy for Put back when the server echoes the same stripped deletion.
        if (next.deletedAt != null && next.deletedAt == here.deletedAt && next.updatedAt == here.updatedAt) {
            return false
        }
        return candidate.replaces(existing)
    }

    /**
     * Whether the server already keeps the record as it is here. The server supplies the author by itself and drops
     * most fields of a deletion, so only what it keeps is compared. Settings are left out, since they are merged.
     */
    internal fun sameStoredCopy(kind: String, incoming: SyncVersion, local: RawRecord, zone: TimeZone): Boolean {
        if (!SyncKinds.isCollection(kind) || RecordStamp.read(local.data, zone) != incoming.stamp) return false
        val here = if (kind !in HelperSync.kinds) local.json
            else JsonObject(local.data + ("createdBy" to (incoming.data["createdBy"] ?: JsonNull))).toString()
        val stored = version(asStored(kind, incoming.json, zone), zone) ?: return false
        val own = version(asStored(kind, here, zone), zone) ?: return false
        // Two that tie both ways are the same record.
        return stored.stamp == own.stamp && !stored.replaces(own) && !own.replaces(stored)
    }

    /** The server's refusal text, not a localised UI message. */
    fun problem(raw: String, now: Instant, zone: TimeZone): String? {
        val stamp = RecordStamp.read(raw, zone) ?: return "A record needs to be an object with an id and an updatedAt."
        if (raw.elementText().length > MAX_RECORD_LENGTH) {
            return "A record can be at most $MAX_RECORD_LENGTH characters of JSON."
        }
        if (stamp.updatedAt > now + maxAhead) {
            return "The record was changed in the future. Check the date and time on the device."
        }
        return null
    }

    /** The server projection only. Never replace a local copy with this when deleting it. */
    fun asStored(kind: String, raw: String, zone: TimeZone): String {
        val record = version(raw, zone) ?: return raw.elementText()
        if (record.stamp.deletedAt == null ||
            (kind in mergeableKinds && record.data.hasValue("mergedIntoId"))
        ) {
            return raw.elementText()
        }
        val projection = buildJsonObject {
            for (name in keptWhenDeleted) {
                // Without a creation date a record is still read by every app, but with one that isn't a date
                // the web app can't read any of its kind
                if (name == "createdAt" && timestamp(record.data[name].string, zone) == null) continue
                if (record.data.hasValue(name)) put(name, record.data.getValue(name))
            }
            if (kind in namedWhenDeletedKinds) keptName(record.data)?.let { put("name", JsonPrimitive(it)) }
        }
        return projectedJson(projection)
    }

    /** The name as the pages read it, or null when there is nothing to show or half a surrogate pair in it. */
    private fun keptName(data: JsonObject): String? = data.webField("name").string?.takeIf { name ->
        name.length <= MAX_KEPT_NAME_LENGTH && DotNetText.trim(name).isNotEmpty() &&
            runCatching { name.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess
    }

    private fun String.elementText() = trim(' ', '\n', '\r', '\t')

    private fun version(raw: String, zone: TimeZone): SyncVersion? =
        raw.recordObject()?.let { SyncVersion.of(raw, it, zone) }

    internal fun containerCount(data: JsonObject): Int? {
        val forPropagation = data.webField("forPropagation") as? JsonPrimitive
        if (forPropagation == null || forPropagation.isString || forPropagation.booleanOrNull != true) return null
        val owned = data.webField("owned") as? JsonPrimitive ?: return null
        return owned.takeIf { !it.isString }?.intOrNull
    }
}

/**
 * The updatedAt a new time has to be worked out from, among every spelling in [records]. Sync reads the exact name
 * and the pages the last spelling, and a save writes them all, so the new time has to pass each of them. Each is
 * corrected by itself, since one that is far ahead must not hide a small lead in another. Null when none can be read.
 */
internal fun updatedToPass(vararg records: JsonObject, now: Instant, zone: TimeZone): String? = records
    .flatMap { data -> data.entries.filter { it.key.isWebField("updatedAt") }.map { it.value.string } }
    .mapNotNull { text -> timestamp(text, zone)?.let { text to SyncRules.nextUpdatedAt(it, now) } }
    .asReversed().maxByOrNull { it.second }?.first

/** The new updatedAt for a change to [data], see [updatedToPass]. */
internal fun nextUpdatedPast(data: JsonObject, now: Instant, zone: TimeZone): Instant {
    val previous = timestamp(updatedToPass(data, now = now, zone = zone), zone) ?: Instant.parse("0001-01-01T00:00:00Z")
    return SyncRules.nextUpdatedAt(previous, now)
}

/** One version of a record, parsed once. [data] is what [json] says. */
internal class SyncVersion private constructor(val json: String, val stamp: RecordStamp, val data: JsonObject) {
    fun replaces(other: SyncVersion): Boolean {
        if (stamp.updatedAt != other.stamp.updatedAt) return stamp.updatedAt > other.stamp.updatedAt
        if (stamp.updatedAt == SyncRules.adoptedAt && stamp.deletedAt == null && other.stamp.deletedAt == null) {
            val incomingCount = SyncRules.containerCount(data)
            val currentCount = SyncRules.containerCount(other.data)
            if (incomingCount != null && currentCount != null && incomingCount != currentCount)
                return incomingCount > currentCount
        }
        return comparable() > other.comparable()
    }

    // Half a surrogate pair counts as the replacement character, which is what the server sends in its place
    private fun comparable(): String {
        val whole = repairedJson(json)
        return canonical(if (whole === json) data else whole.recordObject() ?: data)
    }

    companion object {
        /** Null for what isn't a record with an id and an updatedAt. */
        fun of(json: String, data: JsonObject, zone: TimeZone): SyncVersion? =
            RecordStamp.read(data, zone)?.let { SyncVersion(json, it, data) }
    }
}
