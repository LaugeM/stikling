package app.stikling.core.search

import app.stikling.core.model.SearchText
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * SearchPanel: every prefix must match a word of the title or the page's everyday words.
 * Title-only matches come first; ties keep the menu's order.
 */
fun matchPages(query: String?, names: List<String>, keywords: (Int) -> String = { "" }): List<Int> {
    val words = SearchText.words(query)
    if (words.isEmpty()) return emptyList()
    val byTitle = mutableListOf<Int>()
    val byKeyword = mutableListOf<Int>()
    for (index in names.indices) {
        val title = splitWords(names[index])
        val outsideTitle = words.filterNot { prefix -> title.any { it.startsWith(prefix) } }
        if (outsideTitle.isEmpty()) {
            byTitle += index
        } else {
            val extra = splitWords(keywords(index))
            if (outsideTitle.all { prefix -> extra.any { it.startsWith(prefix) } }) byKeyword += index
        }
    }
    return byTitle + byKeyword
}

/** The words of a text, folded, split on anything that isn't a letter or digit. */
private fun splitWords(text: String): List<String> {
    val words = mutableListOf<String>()
    var current = StringBuilder()
    for (c in SearchText.fold(text)) {
        if (c.isLetterOrDigit()) {
            current.append(c)
        } else if (current.isNotEmpty()) {
            words += current.toString()
            current = StringBuilder()
        }
    }
    if (current.isNotEmpty()) words += current.toString()
    return words
}

/**
 * The last few searches on this device, newest first. Kept on the device only, never synced.
 * Mirrors RecentSearches in the web app's Core.
 */
object RecentSearches {
    const val Max = 5

    /** Puts a search first. The same search in other capitals or with other accents moves up instead of repeating. */
    fun add(recent: List<String>, query: String?): List<String> {
        val text = collapse(query.orEmpty())
        val folded = SearchText.fold(text)
        if (folded.isEmpty()) return recent.take(Max)
        return (listOf(text) + recent.filter { SearchText.fold(it) != folded }).take(Max)
    }

    /** The stored list, or an empty one when it isn't readable. */
    fun parse(stored: String?): List<String> {
        if (stored.isNullOrBlank()) return emptyList()
        return try {
            Json.decodeFromString<List<String?>>(stored)
                .filterNotNull()
                .filter { it.isNotBlank() }
                .take(Max)
        } catch (_: SerializationException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    fun toJson(recent: List<String>): String = Json.encodeToString(recent.take(Max))

    /** Whitespace of any kind, runs of it included, becomes a single space. */
    private fun collapse(text: String): String {
        val result = StringBuilder(text.length)
        var space = false
        for (c in text) {
            if (c.isWhitespace()) {
                space = result.isNotEmpty()
            } else {
                if (space) result.append(' ')
                space = false
                result.append(c)
            }
        }
        return result.toString()
    }
}
