package app.stikling.careintervals

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.care.CareIntervalData
import app.stikling.core.care.CareIntervalInput
import app.stikling.core.care.CareIntervalProblem
import app.stikling.core.edits.EditUnit
import app.stikling.core.model.CareInterval
import app.stikling.core.model.CareScope
import app.stikling.core.model.IntervalUnit
import app.stikling.edits.EditWords
import app.stikling.today.SubjectNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** What the question about a newer version calls the parts of a care interval, which is what the form and the list call them. */
internal class CareIntervalWords(
    private val resources: Resources, private val data: CareIntervalData, private val language: String,
) : EditWords {
    private val locale = CareIntervalTexts.locale(language)
    private val names = SubjectNames(resources)
    private val ownKinds = data.ownKinds.associateBy { it.id }
    private val feeds = data.feeds.associateBy { it.id }

    override fun heading(unit: EditUnit): String = resources.getString(
        when (unit.fields.first()) {
            "kind" -> R.string.ci_what
            "every" -> R.string.ci_how_often
            "fromMonth" -> R.string.ci_when_in_year
            "scope" -> R.string.ci_covers
            else -> R.string.ci_notes
        },
    )

    override fun value(unit: EditUnit, values: JsonObject): String? {
        val input = Json.decodeFromJsonElement(CareIntervalInput.serializer(), values)
        return when (unit.fields.first()) {
            "kind" -> CareIntervalTexts.intervalTitle(resources, interval(input), ownKinds, feeds, language)
            "every" -> CareIntervalTexts.everyCapitalized(resources, input.every, input.unit, locale)
            "fromMonth" -> CareIntervalTexts.monthsText(resources, input.fromMonth, input.toMonth, locale, overNewYear = true)
                ?: resources.getString(R.string.ci_all_year)
            "scope" -> covers(input)
            else -> input.notes
        }
    }

    override fun reason(reason: Enum<*>): String = CareIntervalTexts.problemText(resources, reason as CareIntervalProblem)

    private fun covers(input: CareIntervalInput): String {
        val newPlace = input.placeId?.takeIf { it.startsWith(NEW_PLACE) }?.removePrefix(NEW_PLACE)
        if (newPlace != null) return newPlace
        // The names, since two picks of the same number of plants would read alike
        if (input.scope == CareScope.PickedPlants) return data.plants.filter { it.id in input.plantIds }
            .joinToString { names.plant(it).text }.ifEmpty { resources.getString(R.string.newer_not_here) }
        return CareIntervalTexts.coversText(resources, interval(input), data.activePlants, data.places, language)
    }

    private fun interval(input: CareIntervalInput) = CareInterval(
        id = "question", kind = input.kind, ownKindId = input.ownKindId, feedId = input.feedId, every = input.every, unit = input.unit,
        scope = input.scope, onlySemiHydro = input.onlySemiHydro, placeId = input.placeId, tag = input.tag, plantIds = input.plantIds,
    )
}
