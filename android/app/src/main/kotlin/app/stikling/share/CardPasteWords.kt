package app.stikling.share

import app.stikling.R
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.PropagationType
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.serialization.json.JsonObject

internal data class CardPaste(val subject: String, val type: String, val day: Int?, val detail: String?, val medium: String?) {
    fun line(name: String, text: CardText): String {
        fun lowerFirst(s: String) = if (s == s.uppercase()) s else s.replaceFirstChar(Char::lowercaseChar)
        val kind = lowerFirst(type)
        val titled = if (name.isBlank()) type else text.fmt(R.string.card_paste_subject, arrayOf(name.trim(), kind)).let {
            if (it.startsWith(kind)) it.replaceFirstChar(Char::uppercaseChar) else it
        }
        val subjectLine = day?.let { text.fmt(R.string.card_paste_day, arrayOf<Any>(titled, it)) } ?: titled
        val details = listOfNotNull(detail, medium?.let(::lowerFirst)).joinToString(", ")
        val line = if (details.isEmpty()) subjectLine else text.fmt(R.string.card_paste_details, arrayOf(subjectLine, details))
        return "$line. stikling.app"
    }
}

/** Only the fields ShareMethod.PasteLine uses, already translated; never start from the picture's caption. */
internal fun cardPaste(id: String, data: JsonObject, today: LocalDate, rootLength: String?, medium: String,
    text: CardText): CardPaste {
    fun fmt(id: Int, vararg args: Any) = text.fmt(id, args)
    val started = data.dateField("startedOn")
    fun since(day: LocalDate?) = day?.let { started?.daysUntil(it)?.coerceAtLeast(0) }
    val type = data.cardPropagationType()
    val stage = data.cardStage()
    val active = stage != PropagationStage.Done && stage != PropagationStage.Failed
    val seed = type == PropagationType.Seed
    val first = since(data.dateField("firstRootOn"))
    val seeds = data.intField("seedsGerminated")
    val detail = if (active) when {
        rootLength != null -> fmt(R.string.card_paste_roots, rootLength)
        !seed && first != null -> fmt(R.string.card_words_first_roots, first, "")
        seed && seeds > 0 -> fmt(R.string.card_paste_seeds, seeds, data.intField("initialCount", 1))
        else -> null
    } else {
        val sign = daysToFirstSign(data)
        val after = since(data.dateField("finishedOn"))
        val failed = stage == PropagationStage.Failed
        when {
            sign != null -> fmt(if (seed) R.string.card_words_came_up_in else R.string.card_words_rooted_in, days(sign, text), "")
            after != null -> fmt(if (failed) R.string.card_words_didnt_make_it_after else R.string.card_words_potted_up_after,
                days(after, text), "")
            else -> fmt(if (failed) R.string.card_words_didnt_make_it else R.string.card_words_potted_up, "")
        }
    }
    return CardPaste(id, typeWord(type.name, text), since(today).takeIf { active }, detail, medium.ifBlank { null })
}
