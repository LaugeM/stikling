package app.stikling.core.settings

import app.stikling.core.stock.storedDecimal
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonPrimitive

/** The short month name comes from the same locale as the page, e.g. "Feb" or "feb.". */
fun syncedDateExample(day: LocalDate, style: DateStyle, shortMonth: String, danish: Boolean): String =
    when (style) {
        DateStyle.DayFirst -> day.day.toString() + (if (danish) ". " else " ") + shortMonth + " " + day.year.toString().padStart(4, '0')
        DateStyle.MonthFirst -> shortMonth + " " + day.day + ", " + day.year.toString().padStart(4, '0')
        DateStyle.YearFirst -> day.toString()
    }

/** A fixed decimal shift and a small integer are enough to convert inches without a binary floating point step. */
private fun scaled(digits: String, scale: Int, negative: Boolean): String {
    val padded = digits.padStart(scale + 1, '0')
    val whole = (if (scale == 0) padded else padded.dropLast(scale)).trimStart('0').ifEmpty { "0" }
    val fraction = if (scale == 0) "" else padded.takeLast(scale).trimEnd('0')
    return (if (negative && (whole != "0" || fraction.isNotEmpty())) "-" else "") + whole +
        if (fraction.isEmpty()) "" else "." + fraction
}

private fun product(digits: String, times: Int): String {
    var carry = 0
    return buildString {
        for (c in digits.reversed()) {
            val value = c.digitToInt() * times + carry
            append(value % 10)
            carry = value / 10
        }
        if (carry != 0) append(carry.toString().reversed())
    }.reversed()
}

private fun plusOne(value: String): String {
    val nines = value.takeLastWhile { it == '9' }.length
    val rest = value.dropLast(nines)
    return (if (rest.isEmpty()) "1" else rest.dropLast(1) + (rest.last() + 1)) + "0".repeat(nines)
}

/** The textbox shows at most four decimals in cm; inches round to two with ties to even. */
fun SyncedSettingsPage.potWarningText(): String {
    val value = potWarningCm.removePrefix("-")
    val negative = potWarningCm.startsWith('-')
    val digits = value.replace(".", "")
    val scale = value.substringAfter('.', "").length
    if (lengths == LengthUnit.Centimetres) {
        if (scale <= 4) return potWarningCm
        val shifted = digits.dropLast(scale - 4)
        return scaled(if (digits[shifted.length] >= '5') plusOne(shifted) else shifted, 4, negative)
    }
    // Hundredths of an inch = cm * 10000 / 254. Keep the discarded digits when testing the exact half.
    val shifted = digits + "0000"
    val integer = shifted.dropLast(scale)
    val leftover = shifted.takeLast(scale)
    var remainder = 0
    val quotient = buildString {
        for (c in integer) {
            val next = remainder * 10 + c.digitToInt()
            append(next / 254)
            remainder = next % 254
        }
    }
    val roundUp = remainder > 127 || remainder == 127 && (leftover.any { it != '0' } || quotient.last().digitToInt() % 2 == 1)
    return scaled(if (roundUp) plusOne(quotient) else quotient, 2, negative)
}

/** Null means no write. Clearing, invalid text, and leaving a rounded inch value unchanged do not mutate a pot width. */
fun SyncedSettingsPage.cmFromPotInput(input: String): String? {
    val text = input.trim()
    if (text.isEmpty() || text == potWarningText()) return null
    val value = runCatching { storedDecimal(JsonPrimitive(text)) }.getOrNull() ?: return null
    if (lengths == LengthUnit.Centimetres) return value
    val unsigned = value.removePrefix("-")
    val result = scaled(product(unsigned.replace(".", ""), 254), unsigned.substringAfter('.', "").length + 2, value.startsWith('-'))
    return runCatching { storedDecimal(JsonPrimitive(result)) }.getOrNull()
}
