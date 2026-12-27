package app.stikling.core.today

import app.stikling.core.sync.string
import kotlinx.serialization.json.JsonObject
import app.stikling.core.storage.webField

/** The records named with an @ in a note. The text keeps "@Name", and a name is only a link while the text has it. */
object Mentions {
    /** The mentions whose "@Name" is still in the text, in the order they are in it. */
    internal fun keep(text: String?, mentions: List<JsonObject>): List<JsonObject> {
        val names = mentions.map { it.webField("name").string.orEmpty() }
        return ranges(text, names).map { (_, name) -> mentions[names.indexOf(name)] }.distinct()
    }

    /** Where each "@Name" is in the text. The longest name wins where two start at the same place. */
    fun ranges(text: String?, names: List<String>): List<Pair<IntRange, String>> {
        if (text.isNullOrEmpty()) return emptyList()
        val longest = names.filter { it.isNotEmpty() }.sortedByDescending { it.length }
        val found = mutableListOf<Pair<IntRange, String>>()
        var i = 0
        while (i < text.length) {
            val at = i++
            if (text[at] != '@' || at > 0 && text[at - 1].isLetterOrDigit()) continue
            val name = longest.firstOrNull {
                val end = at + 1 + it.length
                // Not followed by more of a word, so "@Fern" isn't found inside "@Fernando"
                text.startsWith(it, at + 1) && (end == text.length || !text[end].isLetterOrDigit())
            } ?: continue
            i = at + 1 + name.length
            found += at until i to name
        }
        return found
    }
}
