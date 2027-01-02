package app.stikling.core.sync

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.toInstant
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Instant

// System.Text.Json parses at most 64 nested objects/arrays by default.
@OptIn(ExperimentalSerializationApi::class)
internal val wireJson = Json { maxNestingDepth = 64 }

internal fun String.recordObject(): JsonObject? =
    try {
        wireJson.parseToJsonElement(this) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }

internal val JsonElement?.string: String?
    get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

@PublishedApi
internal fun JsonObject.hasValue(key: String) = this[key]?.let { it !== JsonNull } == true

// Dashed lowercase GUIDs sort in Guid.CompareTo order, with unsigned components.
fun guid(text: String?): String? = text?.takeIf(::isDashedGuid)?.lowercase()

// Every record has several ids, so this looks at the characters rather than running a regex.
private fun isDashedGuid(text: String): Boolean {
    if (text.length != 36) return false
    for (i in text.indices) {
        val c = text[i]
        val fits = if (i == 8 || i == 13 || i == 18 || i == 23) c == '-' else c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
        if (!fits) return false
    }
    return true
}

/**
 * The three fields used to compare versions. No local or server record is rewritten.
 * [zone] reads a date or an older timestamp without an offset, as DateTimeOffset does
 * in the time zone of the machine that runs the rule.
 */
data class RecordStamp(val id: String, val updatedAt: Instant, val deletedAt: Instant?) {
    companion object {
        /**
         * The text a timestamp is written as: seven fractional digits and the offset, as the web app
         * writes one. Timestamps count in ticks of 100 ns, as DateTimeOffset does, so anything finer is
         * dropped rather than written as a fraction the format has no room for. With an [offset] the
         * clock reads as it does there, like a time from `GetLocalNow()`.
         */
        fun text(at: Instant, offset: UtcOffset = UtcOffset.ZERO): String {
            val ticks = Instant.fromEpochSeconds(at.epochSeconds, at.nanosecondsOfSecond / 100 * 100)
            val local = ticks.toLocalDateTime(offset.asTimeZone())
            fun two(value: Int) = value.toString().padStart(2, '0')
            val fraction = (ticks.nanosecondsOfSecond / 100).toString().padStart(7, '0')
            val shift = offset.totalSeconds
            val sign = if (shift < 0) '-' else '+'
            val minutes = kotlin.math.abs(shift) / 60
            return "${local.year.toString().padStart(4, '0')}-${two(local.month.number)}-${two(local.day)}" +
                "T${two(local.hour)}:${two(local.minute)}:${two(local.second)}.$fraction" +
                "$sign${two(minutes / 60)}:${two(minutes % 60)}"
        }

        fun read(raw: String, zone: TimeZone): RecordStamp? = raw.recordObject()?.let { read(it, zone) }

        internal fun read(data: JsonObject, zone: TimeZone): RecordStamp? {
            val id = guid(data["id"].string) ?: return null
            if (id == "00000000-0000-0000-0000-000000000000") return null
            val updated = timestamp(data["updatedAt"].string, zone) ?: return null
            val deleted = if (data.hasValue("deletedAt")) timestamp(data["deletedAt"].string, zone) ?: return null else null
            return RecordStamp(id, updated, deleted)
        }
    }
}

private val dateTime = Regex(
    """([0-9]{4}-[0-9]{2}-[0-9]{2})(?:T([0-9]{2}:[0-9]{2})(?::([0-9]{2})(?:\.([0-9]{0,16}))?)?(Z|[+-][0-9]{2}(?::[0-9]{2})?)?)?""",
)
private val earliest = Instant.parse("0001-01-01T00:00:00Z")
private val latest = Instant.parse("9999-12-31T23:59:59.9999999Z")

// DateTimeOffset has 100 ns ticks. A restore can move forward by just one tick.
// TryGetDateTimeOffset reads up to 16 fractional digits but truncates after the seventh.
fun timestamp(value: String?, zone: TimeZone): Instant? {
    if (value == null) return null
    if (isWireTimestamp(value)) {
        return try {
            Instant.parse(value).takeIf { it in earliest..latest }
        } catch (_: IllegalArgumentException) {
            null
        }
    }
    val parts = dateTime.matchEntire(value)?.groupValues ?: return null
    if (parts[1].startsWith("0000") || value.endsWith('.')) return null
    val time = parts[2].ifEmpty { "00:00" }
    val seconds = parts[3].ifEmpty { "00" }
    val fraction = parts[4].take(7).padEnd(7, '0')
    val suffix = parts[5]
    return try {
        val local = LocalDateTime.parse(parts[1] + "T" + time + ":" + seconds + "." + fraction)
        val instant = when (suffix) {
            // Records from Stikling have an offset. Like DateTimeOffset, interpret a
            // date or an older offset-less string in the given local time zone.
            "" -> local.toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)
            "Z" -> local.toInstant(UtcOffset.ZERO)
            else -> {
                val offset = UtcOffset.parse(if (suffix.length == 3) suffix + ":00" else suffix)
                if (offset.totalSeconds !in -50_400..50_400) return null
                local.toInstant(offset)
            }
        }
        instant.takeIf { it in earliest..latest }
    } catch (_: IllegalArgumentException) {
        null
    }
}

/**
 * Whether this is a timestamp as Stikling writes one, with seconds, up to seven decimals and Z or an offset within 14
 * hours. Instant.parse reads those as [timestamp] does, and nearly every timestamp is one.
 */
internal fun isWireTimestamp(text: String): Boolean {
    fun digits(from: Int, to: Int) = to <= text.length && (from until to).all { text[it] in '0'..'9' }
    if (text.length < 20 || text.startsWith("0000")) return false
    if (!digits(0, 4) || text[4] != '-' || !digits(5, 7) || text[7] != '-' || !digits(8, 10) || text[10] != 'T' ||
        !digits(11, 13) || text[13] != ':' || !digits(14, 16) || text[16] != ':' || !digits(17, 19)
    ) return false
    var end = 19
    if (text[end] == '.') {
        end++
        while (end < text.length && text[end] in '0'..'9') end++
        if (end - 20 !in 1..7) return false
    }
    if (end == text.length - 1) return text[end] == 'Z'
    if (end != text.length - 6 || text[end] != '+' && text[end] != '-') return false
    if (!digits(end + 1, end + 3) || text[end + 3] != ':' || !digits(end + 4, end + 6)) return false
    val hours = (text[end + 1] - '0') * 10 + (text[end + 2] - '0')
    return hours < 14 || hours == 14 && text[end + 4] == '0' && text[end + 5] == '0'
}
