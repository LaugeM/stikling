package app.stikling.core.model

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
