package app.stikling.core.sync

private const val ESCAPE_LENGTH = 6

/**
 * The JSON with U+FFFD, the replacement character, in place of each half of a surrogate pair, as
 * Stikling.Core.Sync.JsonText does. The same string when there is none, and nothing else in it changes.
 * It works on the text and not on what was parsed from it, since two names that are only the same once
 * they are repaired have to count in the order they were written. A half can be escaped or, in JSON
 * this app has written itself, stand there as it is.
 */
internal fun repairedJson(json: String): String {
    var result: StringBuilder? = null
    var copied = 0
    var at = 0
    while (at < json.length) {
        val length = json.unitLength(at)
        val unit = if (length == 2) null else json.unitAt(at, length)
        if (unit == null || !unit.isSurrogate()) {
            at += length
            continue
        }

        val next = at + length
        if (unit.isHighSurrogate() && next < json.length) {
            val nextLength = json.unitLength(next)
            if (nextLength != 2 && json.unitAt(next, nextLength).isLowSurrogate()) {
                at = next + nextLength
                continue
            }
        }

        val text = result ?: StringBuilder(json.length).also { result = it }
        text.append(json, copied, at).append("\\ufffd")
        copied = next
        at = next
    }
    return result?.append(json, copied, json.length)?.toString() ?: json
}

// How much of the text the character that starts here takes: itself, an escape of a unit, or a short escape.
// A backslash in JSON is always the start of an escape.
private fun String.unitLength(at: Int): Int = when {
    this[at] != '\\' -> 1
    at + ESCAPE_LENGTH <= length && this[at + 1] == 'u' -> ESCAPE_LENGTH
    else -> 2
}

private fun String.unitAt(at: Int, length: Int): Char =
    if (length == 1) this[at] else substring(at + 2, at + length).toInt(16).toChar()
