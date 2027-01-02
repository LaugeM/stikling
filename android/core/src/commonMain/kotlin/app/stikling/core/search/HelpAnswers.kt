package app.stikling.core.search

import app.stikling.core.model.FoldedText
import app.stikling.core.model.SearchText

/** Only the local, readable help book goes into this index. IDs are the same in both languages. */
data class HelpAnswer(
    val topicId: String, val topicTitle: String, val topicLead: String, val group: String,
    val id: String, val question: String, val answer: String, val essential: Boolean = false,
)

@ConsistentCopyVisibility
data class FoundAnswer internal constructor(
    val row: HelpAnswer, private val questionWords: List<String>, private val answerWords: List<String>,
) {
    fun questionMarks(): List<TextRange> =
        TextSnippet.ranges(FoldedText.from(row.question), questionWords, 0, row.question.length)

    fun snippet(): Snippet = TextSnippet.around(row.answer, answerWords)
}

data class HelpAnswers(val topic: HelpAnswer?, val hits: List<FoundAnswer>,
    val matchingTopics: List<HelpAnswer> = listOfNotNull(topic), val strongCount: Int = hits.size) {
    val isEmpty: Boolean get() = topic == null && hits.isEmpty()
    val preview: List<FoundAnswer> get() = hits.take(3)

    companion object { val Empty = HelpAnswers(null, emptyList()) }
}

/** Search/HelpSearch.cs: direct answer hits before hits that depend on the headings, with book order for ties. */
class HelpAnswerIndex(rows: List<HelpAnswer>) {
    private class Indexed(val row: HelpAnswer) {
        val topic = words(row.topicTitle)
        val heading = words(row.group)
        val question = words(row.question)
        val keywords = words(row.id).let { names ->
            names + names.filter { it.length > 3 && it.endsWith('s') && !it.endsWith("ss") }.map { it.dropLast(1) }
        }
        val answer = words(row.answer).distinct()
    }

    private val entries = rows.map(::Indexed)
    private val topics = entries.distinctBy { it.row.topicId }
    private data class Match(val direct: Boolean, val score: Double, val hit: FoundAnswer)

    fun search(query: String): HelpAnswers {
        val all = words(query)
        val wanted = all.filterNot { it in StopWords }.ifEmpty { all }
        if (wanted.isEmpty()) return HelpAnswers.Empty
        val terms = wanted.mapIndexed { i, w -> Term(w, i == wanted.lastIndex) }
        val matchingTopics = topics.mapNotNull { item ->
            val scores = terms.map { term -> term.best(item.topic) }
            if (scores.any { it == 0.0 }) null else item.row to scores.sum()
        }.sortedByDescending { it.second }.map { it.first }
        val hits = entries.mapNotNull { item ->
            var score = 0.0
            var direct = true
            var inQuestion = true
            val qMarks = mutableSetOf<String>()
            val aMarks = mutableSetOf<String>()
            for (term in terms) {
                val q = term.best(item.question, qMarks)
                val k = term.best(item.keywords)
                val g = term.best(item.heading)
                val t = term.best(item.topic)
                val a = term.best(item.answer, aMarks)
                if (maxOf(q, k, g, t, a) == 0.0) return@mapNotNull null
                score += q + .9 * k + .5 * g + .4 * t + .25 * a
                if (q == 0.0) inQuestion = false
                if (maxOf(q, k, a) < .8) direct = false
            }
            if (inQuestion) {
                score += .5
                if ((0..item.question.size - terms.size).any { start ->
                    terms.indices.all { i -> terms[i].score(item.question[start + i]) > 0 }
                }) score += .3
            }
            if (item.row.essential) score += .1
            Match(direct, score, FoundAnswer(item.row, qMarks.toList(), aMarks.toList()))
        }.sortedWith(compareByDescending<Match> { it.direct }.thenByDescending { it.score })
        return HelpAnswers(matchingTopics.firstOrNull(), hits.map { it.hit }, matchingTopics, hits.count { it.direct })
    }
}

private fun words(raw: String): List<String> = buildList {
    val text = SearchText.fold(raw)
    var start = -1
    for (i in text.indices) {
        if (text[i].isLetterOrDigit()) {
            if (start < 0) start = i
        } else if (start >= 0) {
            add(text.substring(start, i))
            start = -1
        }
    }
    if (start >= 0) add(text.substring(start))
}

private val Endings = "erne ing ene ens es en et er ed e s t".split(' ')
private val Doubled = setOf("erne", "ene", "en", "et", "er")
private fun stem(word: String) = Endings.firstOrNull { word.length - it.length >= 2 && word.endsWith(it) }
    ?.let { word.dropLast(it.length) } ?: word

private fun inflects(a: String, b: String): Boolean {
    val (long, short) = if (a.length > b.length) a to b else b to a
    if (short.length < 2 || long.length - short.length !in 1..5) return false
    return Endings.any { ending ->
        if (!long.endsWith(ending)) false else {
            val root = long.dropLast(ending.length)
            (root == short && (ending in Doubled || !stem(short).endsInDouble())) ||
                (ending in Doubled && root == short + short.last())
        }
    }
}

private fun String.endsInDouble() = length >= 2 && last() == this[lastIndex - 1]

// HelpSearch.ContentWords looks up already-folded tokens in this literal two-language list.
private val StopWords = ("a an the and or of to in on at is are am be been do does did i my me we you your it its " +
    "for with can could should would how what when where why who which if as by from that this there not but any " +
    "og på af til er var være bliver blev det den de en et som om med kan kunne skal jeg du man vi hvad hvor hvordan " +
    "hvornår hvorfor hvem hvilken min mit mine din dit dine har ikke der når så at ud op ned fra ved").split(' ').toSet()

private val Synonyms = buildMap {
    for ((a, b) in listOf("backup" to "sikkerhedskopi", "map" to "kort", "room" to "rum", "spot" to "plads",
        "cutting" to "stikling", "pest" to "skadedyr", "water" to "vand", "light" to "lys",
        "settings" to "indstillinger", "holiday" to "ferie", "away" to "vaek", "sitter" to "passer")) {
        put(a, b)
        put(b, a)
    }
}

/** One memo per typed word: repeated words across long answers are compared only once per query. */
private class Term(private val word: String, private val last: Boolean) {
    private val scores = mutableMapOf<String, Double>()
    private val root = stem(word)
    private val synonyms = listOfNotNull(Synonyms[word], Synonyms[root]).distinct()

    fun score(candidate: String): Double = scores.getOrPut(candidate) {
        when {
            candidate == word -> 1.0
            inflects(word, candidate) -> .85
            synonyms.any { it == candidate || inflects(it, candidate) } -> .8
            word.length >= 2 && (candidate.startsWith(word) || candidate.startsWith(root)) -> if (last) .6 else .35
            else -> 0.0
        }
    }

    fun best(field: List<String>, matches: MutableSet<String>? = null): Double {
        var best = 0.0
        for (candidate in field) {
            val n = score(candidate)
            if (n > 0) matches?.add(candidate)
            if (n > best) best = n
        }
        return best
    }
}
