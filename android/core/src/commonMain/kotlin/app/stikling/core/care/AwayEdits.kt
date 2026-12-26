package app.stikling.core.care

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditShape
import app.stikling.core.plantform.madeFrom
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/** Puts what a form for time away holds together with a stretch that was changed after the form opened. */
object AwayEdits {
    // The kind and the days are chosen together, as in the web app
    private val shape = EditShape(groups = listOf(listOf("kind", "from", "until")))

    private fun fields(of: AwayStretch) = JsonObject(mapOf(
        "kind" to of.kind.wire(), "from" to JsonPrimitive(of.from.toString()), "until" to JsonPrimitive(of.until.toString()),
    ))

    private fun JsonObject.day(name: String) = LocalDate.parse(getValue(name).jsonPrimitive.content)

    /** The kind is the reason, since what is wrong with the days is said in other words for each. */
    private fun errors(values: JsonObject) =
        if (values.day("until") > values.day("from")) emptyList() else listOf(AwayKindWire.read(values.getValue("kind")))

    /** [typed] put together with the stretch as it is stored [now], for a form that was [opened] with another version of it. */
    fun merged(now: AwayStretch, typed: AwayStretch, opened: AwayStretch, answers: EditAnswers): AwayStretch =
        merged(now, typed, fields(opened), answers)

    /**
     * The same for a form that was new when an earlier save of it went through. [tried] is what those saves held, in order.
     * What one of them wrote is the form's own, so the form may change it again without asking.
     */
    fun mergedNew(now: AwayStretch, typed: AwayStretch, tried: List<AwayStretch>, answers: EditAnswers): AwayStretch {
        val stored = fields(now)
        val first = tried.map(::fields)
        val start = if (first.isEmpty() || stored in first) stored else shape.madeFrom(stored, fields(typed), first.last())
        return merged(now, typed, start, answers)
    }

    private fun merged(now: AwayStretch, typed: AwayStretch, start: JsonObject, answers: EditAnswers): AwayStretch {
        val values = shape.merge(start, fields(typed), fields(now), answers, errors = ::errors)
        return now.copy(kind = AwayKindWire.read(values.getValue("kind")), from = values.day("from"), until = values.day("until"))
    }
}
