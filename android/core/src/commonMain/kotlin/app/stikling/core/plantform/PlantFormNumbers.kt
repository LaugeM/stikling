package app.stikling.core.plantform

import app.stikling.core.propagations.twoDecimals
import kotlin.math.floor
import kotlin.math.abs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** The units a person types in. A record always has centimetres, grams and degrees Celsius. */
data class PlantFormUnits(val inches: Boolean = false, val fahrenheit: Boolean = false) {
    /** What a stored number looks like in its box, with a point for the decimals: `Lengths`, `Weights` and `Climate`. */
    internal fun shown(key: String, value: JsonElement?): String {
        val number = (value as? JsonPrimitive)?.takeIf { it != JsonNull } ?: return ""
        val at = number.doubleOrNull ?: return ""
        return when {
            key == "lowestTemperature" -> twoDecimals(rounded(if (fahrenheit) at * 9 / 5 + 32 else at, 1))
            key == "reservoirFillCm" && inches -> twoDecimals(rounded(at / CM_PER_INCH, 2))
            key in weights && inches -> twoDecimals(rounded(at / GRAMS_PER_OUNCE, 1))
            else -> number.contentOrNull.orEmpty()
        }
    }

    /** The value to store for what was typed. Null when it isn't a number. */
    internal fun read(key: String, typed: String): JsonElement? {
        val text = typed.trim().ifEmpty { return JsonNull }
        if (key in whole) return text.toIntOrNull()?.takeIf { text.all { c -> c in '0'..'9' || c == '-' } }?.let(::JsonPrimitive)
        val plain = plain(text, thousands = key in weights) ?: return null
        val at = plain.toDouble()
        return when {
            key in weights -> rounded(if (inches) rounded(at * GRAMS_PER_OUNCE, 1) else at, 0)
                .takeIf { abs(it) < Int.MAX_VALUE }?.let { JsonPrimitive(it.toInt()) }
            key == "lowestTemperature" -> number(rounded(if (fahrenheit) (at - 32) * 5 / 9 else at, 2))
            key == "reservoirFillCm" && inches -> number(rounded(at * CM_PER_INCH, 6))
            else -> Json.parseToJsonElement(plain)
        }
    }

    private companion object {
        const val CM_PER_INCH = 2.54
        const val GRAMS_PER_OUNCE = 28.349523125
        val weights = setOf("dryWeightGrams", "wateredWeightGrams")
        val whole = setOf("count", "waterAt", "quarantineDays")
        val shape = Regex("([-+]?)([0-9]*)(?:[.,]([0-9]*))?")

        /** Halves are rounded away from zero, as Core rounds them. */
        fun rounded(value: Double, decimals: Int): Double {
            var scale = 1.0
            repeat(decimals) { scale *= 10 }
            // A half that a double holds as slightly less is still a half
            val steps = floor(abs(value) * scale + 0.5 + 1e-7) / scale
            return if (value < 0) -steps else steps
        }

        /** Whole numbers have no decimals in the record, and no number is written with an exponent. */
        fun number(value: Double): JsonElement {
            val millionths = kotlin.math.round(abs(value) * 1_000_000).toLong()
            val fraction = (millionths % 1_000_000).toString().padStart(6, '0').trimEnd('0')
            val sign = if (value < 0 && millionths != 0L) "-" else ""
            return Json.parseToJsonElement("$sign${millionths / 1_000_000}" + if (fraction.isEmpty()) "" else ".$fraction")
        }

        /** The number with a point, however it was written. "1,320" is a weight of 1320, as `Weights.TryParse` reads it. */
        fun plain(text: String, thousands: Boolean): String? {
            val digits = if (thousands && Regex("[-+]?[1-9][0-9]{0,2}(,[0-9]{3})+").matches(text)) text.replace(",", "") else text
            val (sign, whole, fraction) = shape.matchEntire(digits)?.destructured ?: return null
            if (whole.isEmpty() && fraction.isEmpty() || whole.length + fraction.length > 15) return null
            val start = whole.trimStart('0').ifEmpty { "0" }
            return (if (sign == "-") "-" else "") + start + if (fraction.isEmpty()) "" else ".$fraction"
        }
    }
}
