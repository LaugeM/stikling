package app.stikling.core.sync

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * This is the comparison key in Stikling.Core.Sync.SyncRules, not a storage format.
 * JsonObject already keeps the last value for an exact duplicate name. Sort decoded keys
 * by UTF-16 code unit, keep arrays in order, and do not round-trip numbers through Double.
 * Half a surrogate pair is replaced before the text is parsed, see [repairedJson].
 */
internal fun canonical(element: JsonElement): String = buildString { writeValue(element, sortKeys = true) }

internal fun projectedJson(element: JsonObject): String = buildString { writeValue(element, sortKeys = false) }

private fun StringBuilder.writeValue(value: JsonElement, sortKeys: Boolean) {
    when (value) {
        is JsonObject -> {
            append('{')
            val keys = if (sortKeys) value.keys.sorted() else value.keys
            for ((index, key) in keys.withIndex()) {
                if (index > 0) append(',')
                writeQuoted(key)
                append(':')
                writeValue(value.getValue(key), sortKeys)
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
        is JsonPrimitive -> if (value.isString) writeQuoted(value.content) else append(value.content)
    }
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
