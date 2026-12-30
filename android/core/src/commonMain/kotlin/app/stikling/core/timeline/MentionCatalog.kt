package app.stikling.core.timeline

import app.stikling.core.model.DotNetText
import app.stikling.core.model.composed
import app.stikling.core.model.displayNameOrder
import app.stikling.core.model.isDanish

/** The current language's name order is worked out once when the picker is needed, not at every keystroke. */
class MentionCatalog(choices: List<MentionChoice>, language: String) {
    private val danish = isDanish(language)
    private val doubleA = Regex("aa|Aa|AA")
    private fun key(text: String): String {
        val nfc = composed(text)
        return (if (danish) nfc.replace(doubleA, "å") else nfc).lowercase()
    }
    private data class Name(val choice: MentionChoice, val name: String, val words: List<String>)
    private val ordered = choices.sortedWith(compareBy(displayNameOrder(language)) { it.name }).map { choice ->
        val name = key(choice.name)
        Name(choice, name, name.split(' ', '-', '\'', '(', ')'))
    }

    /** Prefix, then a prefix of a word in the name, then anywhere in the name, as in C# Mentions.Choose. */
    fun choose(query: String): List<MentionChoice> {
        val typed = key(DotNetText.trim(query))
        val ranks = List(3) { mutableListOf<MentionChoice>() }
        for (candidate in ordered) {
            val rank = when {
                candidate.name.startsWith(typed) -> 0
                candidate.words.any { it.startsWith(typed) } -> 1
                typed in candidate.name -> 2
                else -> continue
            }
            if (ranks[rank].size < 6) ranks[rank] += candidate.choice
            if (ranks[0].size == 6) break
        }
        return ranks.flatten().take(6)
    }
}
