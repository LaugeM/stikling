package app.stikling.readings

import androidx.annotation.StringRes
import app.stikling.R
import app.stikling.core.lights.readRoomValues
import app.stikling.core.plantform.PlantFormUnits
import java.math.BigDecimal
import java.math.RoundingMode

/** What a number box holds, as the parsers read it. A decimal comma is a point. */
internal fun typedNumber(text: String) = text.trim().replace(',', '.')

private val numberFields = setOf("lux", "temperatureC", "humidityPercent", "watts", "hoursPerDay")

/** A stored value as its box shows it, with a decimal comma in Danish. */
internal fun boxShown(field: String, value: String, danish: Boolean) =
    if (danish && field in numberFields) value.replace('.', ',') else value

/** A grow light's watts or hours, within what the web can store. Null when the text isn't a number. */
internal fun lampNumber(text: String?): BigDecimal? {
    val n = text?.let(::typedNumber)?.toBigDecimalOrNull() ?: return null
    if (n.signum() == 0) return BigDecimal.ZERO
    val magnitude = n.precision().toLong() - n.scale().toLong()
    if (magnitude < -28) return BigDecimal.ZERO
    if (magnitude > 29) return null
    val v = if (n.scale() > 28) n.setScale(28, RoundingMode.HALF_EVEN) else n
    return v.takeIf { it.abs() <= BigDecimal("79228162514264337593543950335") }
}

internal fun wholeWatts(number: BigDecimal) =
    number.coerceIn(BigDecimal("-1"), BigDecimal("100000")).setScale(0, RoundingMode.HALF_UP).toInt()

// Lux and watts are whole numbers in the thousands, where "1,000" would be read as 1
private val thousands = Regex("[1-9][0-9]{0,2}([.,][0-9]{3})+")

/**
 * What is wrong with the text in a number box, or null when it can be saved. A blank box is fine. Anything else that
 * doesn't give a value would otherwise be saved as blank, and take what was stored with it.
 */
@StringRes
internal fun numberProblem(field: String, text: String): Int? {
    if (text.isBlank()) return null
    if ((field == "lux" || field == "watts") && thousands.matches(text.trim())) return R.string.r7_numbergrouped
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
        "watts" -> lampNumber(text).let {
            if (it == null) R.string.r7_numberinvalid else R.string.r7_wattsrange.takeIf { _ -> wholeWatts(it) !in 1..5000 }
        }
        "hoursPerDay" -> lampNumber(text).let {
            if (it == null) R.string.r7_numberinvalid else R.string.r7_hoursrange.takeIf { _ ->
                it.signum() < 0 || it > BigDecimal(24) || it.multiply(BigDecimal(2)).stripTrailingZeros().scale() > 0
            }
        }
        else -> null
    }
}
