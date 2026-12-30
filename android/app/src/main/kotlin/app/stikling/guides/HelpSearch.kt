package app.stikling.guides

import app.stikling.core.model.SearchText

internal data class HelpHit(val topic: HelpTopic, val entry: HelpEntry)

/**
 * The answers with every word of [query] in them, the likeliest first. A word matches the start of a word, and counts
 * most in the question and least in the answer.
 */
internal fun HelpText.search(query: String): List<HelpHit> {
    val wanted = SearchText.words(query).flatMap(::splitWords)
    if (wanted.isEmpty()) return emptyList()
    return topics.flatMap { topic ->
        topic.groups.flatMap { group ->
            group.entries.map { entry ->
                val places = listOf(
                    entry.question to 8, group.title to 4, topic.title to 3,
                    entry.answer.joinToString(" ").replace(Tag, " ") to 1,
                ).map { (text, weight) -> splitWords(SearchText.fold(text)) to weight }
                HelpHit(topic, entry) to score(wanted, places)
            }
        }
    }.filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
}

/** Zero unless every word is there. A whole word counts double. */
private fun score(wanted: List<String>, places: List<Pair<List<String>, Int>>): Int {
    var sum = 0
    for (word in wanted) {
        val best = places.maxOf { (words, weight) ->
            when {
                word in words -> weight * 2
                words.any { it.startsWith(word) } -> weight
                else -> 0
            }
        }
        if (best == 0) return 0
        sum += best
    }
    return sum
}

private fun splitWords(folded: String) = folded.split(NotInWord).filter { it.isNotEmpty() }

private val Tag = Regex("<[^>]*>|&[a-z#0-9]+;")
private val NotInWord = Regex("[^\\p{L}\\p{N}]+")
