package app.stikling.guides

import androidx.core.text.HtmlCompat
import app.stikling.core.search.HelpAnswer
import app.stikling.core.search.HelpAnswerIndex

internal data class HelpHit(val topic: HelpTopic, val entry: HelpEntry)

/** From the same localised paragraphs that the Help page can actually open; links and HTML tags are not keywords. */
internal fun HelpText.indexAnswers(): HelpAnswerIndex = HelpAnswerIndex(topics.flatMap { topic ->
    topic.groups.flatMap { group ->
        group.entries.map { entry ->
            val plain = HtmlCompat.fromHtml(entry.answer.joinToString(" "), HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim()
            HelpAnswer(topic.id, topic.title, topic.lead, group.title, entry.id, entry.question, plain, entry.essential)
        }
    }
})

/** All answers to the same query as global search, in the same order. */
internal fun HelpText.search(query: String): List<HelpHit> = answers.search(query).hits.map { hit ->
    val topic = checkNotNull(topic(hit.row.topicId))
    HelpHit(topic, topic.entries.first { it.id == hit.row.id })
}
