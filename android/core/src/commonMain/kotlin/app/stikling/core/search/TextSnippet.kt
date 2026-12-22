package app.stikling.core.search

import app.stikling.core.model.FoldedText

/** A stretch of a snippet that matched, so the screen can make it bold. */
data class TextRange(val start: Int, val length: Int)

data class Snippet(val text: String, val ranges: List<TextRange>)

/**
 * A piece of a note around the first match, cut between words, with the matches found in what is
 * left, so the screen can show the text as it was written with the matches in bold.
 */
object TextSnippet {
    const val BEFORE_MATCH = 60
    const val AFTER_MATCH = 80

    fun around(text: String?, words: List<String>): Snippet {
        val original = text ?: ""
        return around(original, FoldedText.from(original), words)
    }

    internal fun around(text: String, folded: FoldedText, words: List<String>): Snippet {
        var firstAt = Int.MAX_VALUE
        var firstLength = 0
        for (word in words) {
            if (word.isEmpty()) continue
            val at = folded.text.indexOf(word)
            if (at >= 0 && (at < firstAt || (at == firstAt && word.length > firstLength))) {
                firstAt = at
                firstLength = word.length
            }
        }

        // Every word matched somewhere else, so there is nothing in the text to show around.
        if (firstAt == Int.MAX_VALUE) {
            val cut = minOf(text.length, BEFORE_MATCH + AFTER_MATCH)
            val shortened = if (cut < text.length) text.substring(0, cut).trimEnd() + "…" else text
            return Snippet(shortened, emptyList())
        }

        val matchStart = folded.starts[firstAt]
        val matchEnd = folded.ends[firstAt + firstLength - 1]

        var start = maxOf(0, matchStart - BEFORE_MATCH)
        if (start > 0 && text[start - 1] != ' ') {
            val space = text.indexOf(' ', start)
            start = if (space in 0..<matchStart) space + 1 else text.lastIndexOf(' ', matchStart) + 1
        }

        var end = minOf(text.length, matchEnd + AFTER_MATCH)
        if (end < text.length && text[end] != ' ') {
            val space = text.lastIndexOf(' ', end - 1)
            end = if (space >= matchEnd) {
                space
            } else {
                val next = text.indexOf(' ', end)
                if (next >= 0) next else text.length
            }
        }

        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < text.length) "…" else ""
        val snippet = prefix + text.substring(start, end) + suffix

        val shifted = ranges(folded, words, start, end).map { range ->
            TextRange(range.start - start + prefix.length, range.length)
        }
        return Snippet(snippet, shifted)
    }

    internal fun ranges(folded: FoldedText, words: List<String>, from: Int, to: Int): List<TextRange> {
        val hits = mutableListOf<Pair<Int, Int>>()
        for (word in words) {
            if (word.isEmpty()) continue
            var at = folded.text.indexOf(word)
            while (at >= 0) {
                val start = maxOf(from, folded.starts[at])
                val end = minOf(to, folded.ends[at + word.length - 1])
                if (end > start) hits += start to end
                at = folded.text.indexOf(word, at + 1)
            }
        }

        val merged = mutableListOf<TextRange>()
        var openStart = -1
        var openEnd = -1
        for ((start, end) in hits.sortedBy { it.first }) {
            if (openStart >= 0 && start <= openEnd) {
                openEnd = maxOf(openEnd, end)
            } else {
                if (openStart >= 0) merged += TextRange(openStart, openEnd - openStart)
                openStart = start
                openEnd = end
            }
        }
        if (openStart >= 0) merged += TextRange(openStart, openEnd - openStart)
        return merged
    }
}
