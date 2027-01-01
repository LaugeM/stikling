package app.stikling.readings

import androidx.annotation.StringRes
import app.stikling.R
import app.stikling.core.lights.GrowLightNumber
import app.stikling.core.lights.readRoomValues
import app.stikling.core.plantform.PlantFormUnits

/** What a number box holds, as the parsers read it. A decimal comma is a point. */
internal fun typedNumber(text: String) = text.trim().replace(',', '.')

private val numberFields = setOf("lux", "temperatureC", "humidityPercent", "watts", "hoursPerDay")

/** A stored value as its box shows it, with a decimal comma in Danish. */
internal fun boxShown(field: String, value: String, danish: Boolean): String {
    val shown = when (field) {
        "hoursPerDay" -> GrowLightNumber.shownHours(value)
        "watts" -> value.toIntOrNull()?.toString() ?: value
        else -> value
    }
    return if (danish && field in numberFields) shown.replace('.', ',') else shown
}

@StringRes
private fun GrowLightNumber.warning() = when (problem) {
    GrowLightNumber.Problem.GroupedWatts -> R.string.r7_numbergrouped
    GrowLightNumber.Problem.NotANumber -> R.string.r7_numberinvalid
    GrowLightNumber.Problem.WattsRange -> R.string.r7_wattsrange
    GrowLightNumber.Problem.HoursRange -> R.string.r7_hoursrange
    null -> null
}

// Lux is a whole number in the thousands, where "1,000" would be read as 1.
private val thousands = Regex("[1-9][0-9]{0,2}([.,][0-9]{3})+")

/**
 * What is wrong with the text in a number box, or null when it can be saved. A blank box is fine. Anything else that
 * doesn't give a value would otherwise be saved as blank, and take what was stored with it.
 */
@StringRes
internal fun numberProblem(field: String, text: String): Int? {
    if (field == "watts") return GrowLightNumber.watts(text).warning()
    if (field == "hoursPerDay") return GrowLightNumber.hours(text).warning()
    if (text.isBlank()) return null
    if (field == "lux" && thousands.matches(text.trim())) return R.string.r7_numbergrouped
    return when (field) {
        "lux", "temperatureC", "humidityPercent" -> {
            // The temperature parser takes any number as it is
            val read = PlantFormUnits().readRoomValues(null, typedNumber(text), null).temperatureC
            when {
                read == null -> R.string.r7_numberinvalid
                field == "lux" && typedNumber(text).startsWith("-") -> R.string.room_readings_reading_lux_range
                else -> null
            }
        }
        else -> null
    }
}
