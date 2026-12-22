package app.stikling.core.model

/**
 * The text as a search compares it: lower case, with a letter and its accent as one character. A
 * keyboard, or a name copied from elsewhere, can write å as an a followed by a ring, and the web app
 * counts the two as the same.
 *
 * Lower case comes first, since some letters, like ǰ, only have the one character in lower case.
 */
internal fun String.searchText() = composed(lowercase())

/** The text in Unicode normalization form C. */
internal expect fun composed(text: String): String

/** The text in Unicode normalization form D. */
internal expect fun decomposed(text: String): String

/** Makes text comparable for global search: no accents, no capitals, and Danish letters folded. */
object SearchText {
    /**
     * "Café" becomes "cafe" and "ALOCASIA" becomes "alocasia". Null becomes an empty string. The
     * Danish letters fold like å loses its ring: å to a, ø to o (as ö), and æ to ae, so "Blåbær"
     * and "blabaer" find each other and so do "Rød" and "rod".
     */
    fun fold(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        val folded = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val end = nextRuneEnd(text, i)
            FoldedText.append(folded, text, i, end, null, null)
            i = end
        }
        return folded.toString()
    }

    /** The words of a query, folded. Empty for an empty or blank query. */
    fun words(query: String?): List<String> {
        if (query.isNullOrEmpty()) return emptyList()
        val result = mutableListOf<String>()
        var start = -1
        for (i in query.indices) {
            if (DotNetText.isWhiteSpace(query[i])) {
                if (start >= 0) {
                    val word = fold(query.substring(start, i))
                    if (word.isNotEmpty()) result += word
                    start = -1
                }
            } else if (start < 0) {
                start = i
            }
        }
        if (start >= 0) {
            val word = fold(query.substring(start))
            if (word.isNotEmpty()) result += word
        }
        return result
    }
}

/**
 * Text folded for matching, with where each folded character came from in the original, so a match
 * can be shown in the text as it was written.
 */
internal class FoldedText private constructor(
    val text: String,
    /** For each folded character, where its original character starts. */
    val starts: IntArray,
    /** For each folded character, where its original character ends (exclusive). */
    val ends: IntArray,
) {
    companion object {
        fun from(original: String?): FoldedText {
            if (original.isNullOrEmpty()) return FoldedText("", IntArray(0), IntArray(0))
            val text = StringBuilder(original.length)
            val starts = mutableListOf<Int>()
            val ends = mutableListOf<Int>()
            var i = 0
            while (i < original.length) {
                val end = nextRuneEnd(original, i)
                append(text, original, i, end, starts, ends)
                i = end
            }
            return FoldedText(text.toString(), starts.toIntArray(), ends.toIntArray())
        }

        internal fun append(
            out: StringBuilder,
            source: String,
            start: Int,
            end: Int,
            starts: MutableList<Int>?,
            ends: MutableList<Int>?,
        ) {
            fun add(c: Char) {
                out.append(c)
                starts?.add(start)
                ends?.add(end)
            }

            if (end - start == 1) {
                val c = source[start]
                if (c.code < 128) {
                    add(if (c in 'A'..'Z') (c.code + 32).toChar() else c)
                    return
                }
            }

            val norm = decomposed(source.substring(start, end))
            for (c in norm) {
                if (c.category == CharCategory.NON_SPACING_MARK) continue
                when (c.lowercaseChar()) {
                    'ø' -> add('o')
                    'æ' -> {
                        add('a')
                        add('e')
                    }
                    else -> add(c.lowercaseChar())
                }
            }
        }
    }
}

private fun nextRuneEnd(text: String, index: Int): Int =
    if (index + 1 < text.length && text[index].isHighSurrogate() && text[index + 1].isLowSurrogate()) {
        index + 2
    } else {
        index + 1
    }
