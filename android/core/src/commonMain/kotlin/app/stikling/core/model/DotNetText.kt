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
}
