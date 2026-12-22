package app.stikling.core.crosses

import app.stikling.core.model.DotNetText
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.offsetAt
import kotlinx.serialization.json.*
import kotlin.time.Instant

// System.Text.Json reads known Web model fields without regard to case. If spellings
// repeat, the last one sets the property. Update that same member without touching extensions.
internal fun JsonObject.seedFieldName(key: String): String {
    val name = DotNetText.ignoreCaseKey(key)
    return keys.lastOrNull { DotNetText.ignoreCaseKey(it) == name } ?: key
}

internal fun JsonObject.seedField(key: String): JsonElement? = get(seedFieldName(key))

/** The entity repositories share the same collection, permission, and timestamp rules. */
internal class SeedRecordEdits(val context: WriteContext, private val role: CollectionRole) {
    fun check(kind: String, raw: RawRecord? = null) {
        require(context.space.owner == RecordOwner.Collection)
        require(raw == null || (raw.key.space == context.space && raw.key.kind == kind))
        require(HelperSync.maySend(kind, raw?.json ?: "{}", context.createdBy.orEmpty(), role)) {
            "This role cannot change the record."
        }
    }

    fun new(kind: String, fields: JsonObject): RecordWrite.New {
        val raw = buildJsonObject {
            fields.forEach { (k, v) -> put(k, v) }
            put("id", requireNotNull(guid(context.newId())))
            put("createdAt", stamp(context.now))
            put("updatedAt", stamp(context.now))
            put("deletedAt", JsonNull)
        }
        return RecordWrite.New(RawRecord.read(context.space, kind, raw.toString()))
    }

    private fun time(raw: JsonObject, key: String): Instant {
        val v = raw.seedField(key) ?: return MIN_INSTANT
        return requireNotNull(timestamp(v.string, context.zone)) { "Invalid timestamp in " + key }
    }
    private fun nextTime(raw: JsonObject): String {
        val last = time(raw, "updatedAt")
        val next = SyncRules.nextUpdatedAt(last, context.now)
        if (next == context.now) return stamp(next)
        val text = raw.seedField("updatedAt").string.orEmpty()
        val offset = when {
            text.endsWith("Z") -> UtcOffset.ZERO
            else -> Regex("""([+-]\d\d(?::\d\d)?)$""").find(text.substringAfter('T', ""))?.value
                ?.let { UtcOffset.parse(if (it.length == 3) it + ":00" else it) } ?: context.zone.offsetAt(last)
        }
        return stamp(next, offset)
    }
    fun edit(raw: RawRecord, fields: List<JsonEdit>): RecordWrite.Edit {
        val data = raw.data
        return RecordWrite.Edit(raw.key, buildList {
            addAll(fields)
            if (time(data, "createdAt") == MIN_INSTANT) add(set(data.seedFieldName("createdAt"), JsonPrimitive(stamp(context.now))))
            add(set(data.seedFieldName("updatedAt"), JsonPrimitive(nextTime(data))))
        })
    }
    fun delete(kind: String, raw: RawRecord?): List<RecordWrite> {
        check(kind, raw)
        if (raw == null) return emptyList()
        val data = raw.data
        if (data.seedField("deletedAt")?.let { it != JsonNull } == true) {
            time(data, "deletedAt")
            return emptyList()
        }
        val stamp = JsonPrimitive(nextTime(data))
        return listOf(RecordWrite.Edit(raw.key, listOf(set(data.seedFieldName("updatedAt"), stamp), set(data.seedFieldName("deletedAt"), stamp))))
    }
    companion object {
        fun set(key: String, value: JsonElement) = JsonEdit.Set(listOf(JsonStep.Field(key)), value)
        fun stamp(at: Instant, offset: UtcOffset = UtcOffset.ZERO): String {
            val text = RecordStamp.text(at, offset)
            return text.take(19) + text.substring(19, 27).trimEnd('0').trimEnd('.') + text.substring(27)
        }
    }
}
