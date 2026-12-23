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
data class PlantFormUnits(val inches: Boolean = false, val fahrenheit: Boolean = false, val danish: Boolean = false) {
    /** What a stored number looks like in its box, with a point for the decimals: `Lengths`, `Weights` and `Climate`. */
    fun shown(key: String, value: JsonElement?): String {
        val number = (value as? JsonPrimitive)?.takeIf { it != JsonNull } ?: return ""
        val at = number.doubleOrNull ?: return ""
        return when {
            key == "lowestTemperature" -> twoDecimals(rounded(if (fahrenheit) at * 9 / 5 + 32 else at, 1))
            key == "reservoirFillCm" && inches -> twoDecimals(rounded(at / CM_PER_INCH, 2))
            key == "cormSizeMm" && inches -> twoDecimals(rounded(at / MM_PER_INCH, 2))
            key in weights && inches -> twoDecimals(rounded(at / GRAMS_PER_OUNCE, 1))
            else -> number.contentOrNull.orEmpty()
        }
    }

    /** [shown] with the sign the person's language has for the decimals, as a box shows it. */
    fun boxed(key: String, value: JsonElement?) = shown(key, value).let { if (danish) it.replace('.', ',') else it }

    /** The value to store for what was typed. Null when it isn't a number. */
    fun read(key: String, typed: String): JsonElement? {
        val text = typed.trim().ifEmpty { return JsonNull.takeUnless { key in needed } }
        if (key in whole) return text.toIntOrNull()?.takeIf { text.all { c -> c in '0'..'9' || c == '-' } }?.let(::JsonPrimitive)
        val plain = (if (key in prices) inOwnMarks(text) else plain(text, thousands = key in weights)) ?: return null
        val at = plain.toDouble()
        return when {
            key in weights -> rounded(if (inches) rounded(at * GRAMS_PER_OUNCE, 1) else at, 0)
                .takeIf { abs(it) < Int.MAX_VALUE }?.let { JsonPrimitive(it.toInt()) }
            key == "lowestTemperature" -> number(rounded(if (fahrenheit) (at - 32) * 5 / 9 else at, 2))
            key == "reservoirFillCm" && inches -> number(rounded(at * CM_PER_INCH, 6))
            key == "cormSizeMm" && inches -> number(rounded(at * MM_PER_INCH, 6))
            else -> Json.parseToJsonElement(plain)
        }
    }

    /**
     * A number typed in the person's own marks, with a point for the decimals and no thousands marks, or null when it
     * isn't one. A group of exactly three digits after the language's thousands mark is thousands, so Danish "1.500"
     * and English "1,500" are 1500 and "1.500,50" and "1,500.50" are 1500.50, while "1.5" and "1,5" still mean one and
     * a half. The rest goes by the plain rule, and a mix that can't be read is null. Prices are read this way, and so
     * are the numbers of the stock.
     */
    fun inOwnMarks(typed: String): String? {
        val text = typed.trim()
        val thousands = if (danish) '.' else ','
        val decimal = if (danish) ',' else '.'
        val grouped = Regex("([-+]?)([1-9][0-9]{0,2})((?:${Regex.escape(thousands.toString())}[0-9]{3})+)" +
            "(?:${Regex.escape(decimal.toString())}([0-9]+))?")
        val match = grouped.matchEntire(text) ?: return plain(text, thousands = false)
        val (sign, first, groups, fraction) = match.destructured
        val whole = first + groups.replace(thousands.toString(), "")
        if (whole.length + fraction.length > 15) return null
        return (if (sign == "-") "-" else "") + whole + if (fraction.isEmpty()) "" else ".$fraction"
    }

    private companion object {
        const val CM_PER_INCH = 2.54
        const val MM_PER_INCH = 25.4
        const val GRAMS_PER_OUNCE = 28.349523125
        val prices = setOf("pricePaid", "soldPrice")
        val weights = setOf("dryWeightGrams", "wateredWeightGrams")
        /** The counts of a propagation, which always have a number. */
        val needed = setOf("initialCount", "pottedUpCount", "failedCount", "givenAwayCount")
        val whole = needed + setOf("count", "waterAt", "quarantineDays", "seedsGerminated", "waterChangeDays", "spareCount")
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

        /** The number with a point, however it was written, or null when it isn't one. */
        fun plain(text: String, thousands: Boolean): String? {
            val digits = if (thousands) withoutThousands(text) ?: return null else text
            val (sign, whole, fraction) = shape.matchEntire(digits)?.destructured ?: return null
            if (whole.isEmpty() && fraction.isEmpty() || whole.length + fraction.length > 15) return null
            val start = whole.trimStart('0').ifEmpty { "0" }
            return (if (sign == "-") "-" else "") + start + if (fraction.isEmpty()) "" else ".$fraction"
        }

        /**
         * `Weights.TryParse`: a comma before exactly three digits separates thousands, so "1,320" is 1320. With both a
         * point and a comma the last one is the decimal sign. One of them more than once separates thousands.
         */
        fun withoutThousands(text: String): String? {
            val marks = text.filter { it == '.' || it == ',' }
            val last = marks.lastOrNull() ?: return text
            val decimals = when {
                marks.toSet().size == 2 -> if (marks.count { it == last } == 1) last else return null
                marks.length > 1 -> null
                last == ',' && Regex("[-+]?[1-9][0-9]{0,2},[0-9]{3}").matches(text) -> null
                else -> last
            }
            val whole = if (decimals == null) text else text.substringBeforeLast(decimals)
            val fraction = if (decimals == null) "" else text.substringAfterLast(decimals)
            val separator = whole.firstOrNull { it == '.' || it == ',' }
            if (separator != null && !Regex("[-+]?[0-9]{1,3}([$separator][0-9]{3})+").matches(whole)) return null
            return whole.filterNot { it == separator } + if (fraction.isEmpty()) "" else ".$fraction"
        }
    }
}
