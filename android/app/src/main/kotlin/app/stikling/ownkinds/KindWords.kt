package app.stikling.ownkinds

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.care.CareKind
import app.stikling.core.edits.EditUnit
import app.stikling.edits.EditWords
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** What the question about a newer version calls the parts of an own kind of care or measurement, as their sheets do. */
internal class KindWords(private val resources: Resources) : EditWords {
    override fun heading(unit: EditUnit) = resources.getString(when (unit.fields.first()) {
        "countsAs" -> R.string.own_kinds_care_counts_as
        "onHistory" -> R.string.own_kinds_care_on_history
        else -> R.string.own_kinds_care_name
    })

    override fun value(unit: EditUnit, values: JsonObject): String? {
        val field = unit.fields.first()
        val value = values[field] as? JsonPrimitive
        return when (field) {
            "countsAs" -> resources.getString(when (value?.intOrNull) {
                CareKind.Watered.ordinal -> R.string.own_kinds_care_watering
                CareKind.Fertilised.ordinal -> R.string.own_kinds_care_feed
                else -> R.string.own_kinds_care_neither
            })
            "onHistory" -> resources.getString(if (value?.booleanOrNull == true) R.string.newer_yes else R.string.newer_no)
            else -> value?.contentOrNull
        }
    }

    // Every version can be saved, so there is never one to give
    override fun reason(reason: Any) = reason.toString()
}
