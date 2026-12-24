package app.stikling.core.sync

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * This is the comparison key in Stikling.Core.Sync.SyncRules, not a storage format.
 * JsonObject already keeps the last value for an exact duplicate name. Sort decoded keys
 * by UTF-16 code unit, keep arrays in order, and do not round-trip numbers through Double.
 * Half a surrogate pair counts as U+FFFD, which is what the server sends in its place.
 */
internal fun canonical(element: JsonElement): String = buildString { writeValue(element, sortKeys = true) }

internal fun projectedJson(element: JsonObject): String = buildString { writeValue(element, sortKeys = false) }

private fun StringBuilder.writeValue(value: JsonElement, sortKeys: Boolean) {
    when (value) {
        is JsonObject -> {
            append('{')
            // Two names can be the same once repaired, and then the last one counts.
            // An exact name that comes again further on counts from where it first stood
            val fields = value.entries.associate { it.key.repaired() to it.value }
            val keys = if (sortKeys) fields.keys.sorted() else fields.keys
            for ((index, key) in keys.withIndex()) {
                if (index > 0) append(',')
                writeQuoted(key)
                append(':')
                writeValue(fields.getValue(key), sortKeys)
            }
            append('}')
        }
        is JsonArray -> {
            append('[')
            value.forEachIndexed { index, item ->
                if (index > 0) append(',')
                writeValue(item, sortKeys)
            }
            append(']')
        }
        is JsonPrimitive -> if (value.isString) writeQuoted(value.content.repaired()) else append(value.content)
    }
}

private const val REPLACEMENT = '\uFFFD'

private fun String.repaired(): String {
    fun isHalf(at: Int) = when {
        this[at].isHighSurrogate() -> getOrNull(at + 1)?.isLowSurrogate() != true
        this[at].isLowSurrogate() -> getOrNull(at - 1)?.isHighSurrogate() != true
        else -> false
    }
    if (indices.none(::isHalf)) return this
    return buildString(length) { for (at in this@repaired.indices) append(if (isHalf(at)) REPLACEMENT else this@repaired[at]) }
}

private const val hex = "0123456789ABCDEF"

// Utf8JsonWriter's default encoder escapes HTML-sensitive characters and all non-ASCII.
// For a supplementary character it writes a pair of uppercase UTF-16 escapes.
private fun StringBuilder.writeQuoted(value: String) {
    append('"')
    for (ch in value) {
        when (ch) {
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\t' -> append("\\t")
            '\n' -> append("\\n")
            '\u000C' -> append("\\f")
            '\r' -> append("\\r")
            else -> if (ch in ' '..'~' && ch !in "\"&'+<>\u0060") {
                append(ch)
            } else {
                append("\\u")
                for (shift in 12 downTo 0 step 4) append(hex[(ch.code ushr shift) and 15])
            }
        }
    }
    append('"')
}
