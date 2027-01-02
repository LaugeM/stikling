package app.stikling.core.model

import app.stikling.core.storage.isWebField

/** Text rules as .NET applies them in Core, where Kotlin's own differ in small ways. */
internal object DotNetText {
    // char.IsWhiteSpace. Kotlin's isWhitespace also counts U+001C to U+001F and leaves out U+0085.
    fun isWhiteSpace(c: Char) = when (c.code) {
        in 0x09..0x0D, 0x20, 0x85, 0xA0, 0x1680, in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
        else -> false
    }

    fun trimStart(text: String) = text.dropWhile(::isWhiteSpace)

    fun trim(text: String) = text.dropWhile(::isWhiteSpace).dropLastWhile(::isWhiteSpace)

    /**
     * `ToLower` for English and Danish: one character at a time, so "\u0130" gives "i" and a capital sigma
     * always gives the small one, which Kotlin's own lowercase() does not.
     */
    fun lower(text: String): String = buildString {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                append(text.substring(i, i + 2).lowercase())
                i += 2
            } else {
                append(c.lowercaseChar())
                i++
            }
        }
    }

    /** `ToLowerInvariant`, which leaves "\u0130" as it is where [lower] gives "i". */
    fun lowerInvariant(text: String): String = text.split('\u0130').joinToString("\u0130") { lower(it) }

    /** "monstera " becomes "Monstera", as Core's `PlantNames.Genus` writes it. Null when nothing was typed. */
    fun genus(text: String?): String? = text?.let(::trim)?.ifEmpty { null }?.let {
        val first = it.first()
        // ToUpperInvariant leaves the dotless i as it is
        (if (first == '\u0131') first else first.uppercaseChar()) + lowerInvariant(it.drop(1))
    }

    /** " Deliciosa" becomes "deliciosa", as Core's `PlantNames.Species` writes it. Null when nothing was typed. */
    fun species(text: String?): String? = text?.let(::trim)?.ifEmpty { null }?.let(::lowerInvariant)

    /**
     * Two texts are equal under `StringComparison.OrdinalIgnoreCase` when these are equal. It upper-cases one
     * character at a time, except that the dotless i and the long s stay as they are.
     */
    fun ignoreCaseKey(text: String): String = buildString {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                append(text.substring(i, i + 2).uppercase())
                i += 2
            } else {
                append(if (c == '\u0131' || c == '\u017F') c else c.uppercaseChar())
                i++
            }
        }
    }
}

/** `Enum.TryParse` followed by `Enum.IsDefined` as Core reads an enum stored as text. */
internal object DotNetEnum {
    /**
     * What Core accepts: a name (case sensitive), a whole number, or several names joined by commas, which
     * combine their numbers bit by bit. Surrounding spaces are allowed. Only enums numbered from 0 in order
     * are read this way, as every enum Core stores as text is. With [ignoreCase] the names match in any
     * letter case, as the strict converter Core puts on an enum type reads them.
     */
    fun <T : Enum<T>> parse(text: String, entries: List<T>, ignoreCase: Boolean = false): T? {
        return index(text, entries.size, ignoreCase) { entries[it].name }?.let(entries::get)
    }

    fun index(text: String, size: Int, ignoreCase: Boolean, nameAt: (Int) -> String): Int? {
        val value = DotNetText.trimStart(text)
        val first = value.firstOrNull() ?: return null
        val number = if (first in '0'..'9' || first == '-' || first == '+') parseNumber(value) else parseNames(value, size, ignoreCase, nameAt)
        return number?.takeIf { it in 0 until size }
    }

    // Like int.Parse with a leading sign. Spaces and line breaks may follow, then only NULs.
    private fun parseNumber(value: String): Int? {
        var i = 0
        val negative = value[0] == '-'
        if (value[0] == '-' || value[0] == '+') i++
        val start = i
        while (i < value.length && value[i] in '0'..'9') i++
        if (i == start) return null
        val digits = value.substring(start, i).trimStart('0')
        while (i < value.length && (value[i] == ' ' || value[i] in '\t'..'\r')) i++
        if (value.substring(i).any { it != '\u0000' }) return null
        // Only a small number can name a value, so anything longer, or negative, is not one
        if (digits.length > 2) return null
        val number = digits.toIntOrNull() ?: 0
        return if (negative && number != 0) null else number
    }

    private fun parseNames(value: String, size: Int, ignoreCase: Boolean, nameAt: (Int) -> String): Int? {
        var number = 0
        for (token in value.split(',')) {
            val name = DotNetText.trim(token)
            val entry = (0 until size).firstOrNull {
                if (ignoreCase) nameAt(it).isWebField(name) else nameAt(it) == name
            } ?: return null
            number = number or entry
        }
        return number
    }
}
