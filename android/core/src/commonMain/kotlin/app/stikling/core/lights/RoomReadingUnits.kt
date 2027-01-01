package app.stikling.core.lights

import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.stock.compareDecimal
import app.stikling.core.stock.storedDecimal
import kotlinx.serialization.json.JsonPrimitive

/** The sheet parses invariant decimal input, even when its labels are Danish. */
internal fun sheetNumber(text: String?): String? = text?.trim()?.takeIf { it.isNotEmpty() }?.let {
    try { storedDecimal(JsonPrimitive(it)) } catch (_: IllegalArgumentException) { null }
}

private data class Signed(val minus: Boolean, val digits: String)
private fun clean(s: String) = s.trimStart('0').ifEmpty { "0" }

private fun unsignedTimes(a: String, n: Int): String {
    var carry = 0
    return clean(buildString {
        for (c in a.reversed()) {
            val x = c.digitToInt() * n + carry
            append(x % 10); carry = x / 10
        }
        while (carry > 0) { append(carry % 10); carry /= 10 }
    }.reversed())
}

private fun signedSum(x: Signed, y: Signed): Signed {
    val cmp = compareValuesBy(x.digits, y.digits, { it.length }, { it })
    val (a,b) = if (cmp >= 0) x to y else y to x
    val plus = a.minus == b.minus
    var carry = 0
    val digits = buildString {
        for (i in a.digits.indices.reversed()) {
            val z = b.digits.getOrNull(i - a.digits.length + b.digits.length)?.digitToInt() ?: 0
            val v = a.digits[i].digitToInt() + (if (plus) z else -z) + carry
            append((v + 10) % 10); carry = when { v >= 10 -> 1; v < 0 -> -1; else -> 0 }
        }
        if (carry > 0) append(carry)
    }.reversed()
    return Signed(a.minus, clean(digits))
}

// Return (value * mul + shift) / divisor, rounded once at a decimal place, away from zero.
private fun convert(value: String, mul: Int, shift: Int, divisor: Int, decimals: Int): String {
    val plain = value.removePrefix("-")
    val scale = plain.substringAfter('.', "").length
    val product = Signed(value.startsWith('-'), unsignedTimes(plain.replace(".", ""), mul))
    val shifted = signedSum(product, Signed(shift < 0, clean(kotlin.math.abs(shift).toString() + "0".repeat(scale))))
    var rest = 0
    val dividend = shifted.digits + "0".repeat(decimals + 1)
    val quotient = buildString { for (c in dividend) {
        rest = rest * 10 + c.digitToInt(); append(rest / divisor); rest %= divisor
    } }.padStart(scale + decimals + 2, '0')
    val upto = quotient.dropLast(scale)
    val integer = clean(upto.dropLast(1))
    val rounded = if (upto.last() >= '5') signedSum(Signed(false, integer), Signed(false, "1")).digits else integer
    if (rounded == "0") return "0"
    val pad = rounded.padStart(decimals + 1, '0')
    val body = if (decimals == 0) pad else (pad.dropLast(decimals) + "." + pad.takeLast(decimals)).trimEnd('0').trimEnd('.')
    return (if (shifted.minus) "-" else "") + body
}

private fun bounded(value: String, cap: String): String {
    val abs = value.removePrefix("-")
    return if (compareDecimal(abs, cap) <= 0) value else (if (value.startsWith('-')) "-" else "") + cap
}

data class RoomReadingValues(val lux: Int?, val temperatureC: String?, val humidity: Int?) {
    val hasValue get() = lux != null || temperatureC != null || humidity != null
}

fun PlantFormUnits.readRoomValues(light: String?, temperature: String?, humidity: String?) = RoomReadingValues(
    sheetNumber(light)?.takeUnless { it.startsWith('-') }?.let { bounded(it, "1000000") }?.let {
        (if (inches) convert(it, 10764, 0, 1000, 0) else convert(it, 1, 0, 1, 0)).toInt()
    },
    sheetNumber(temperature)?.let { if (fahrenheit) convert(it, 5, -160, 9, 1) else convert(it, 1, 0, 1, 1) },
    sheetNumber(humidity)?.let { convert(bounded(it, "1000"), 1, 0, 1, 0).toInt() },
)

// LightGuess.cs rounds the 200, 500 and 1,000 fc boundaries into stored lux.
internal const val MEDIUM_LUX = 2153
internal const val BRIGHT_LUX = 5382
internal const val DIRECT_LUX = 10764

enum class RoomLightGuess { Low, Medium, BrightIndirect, DirectSun }
fun roomLightGuess(lux: Int) = when {
    lux < MEDIUM_LUX -> RoomLightGuess.Low
    lux < BRIGHT_LUX -> RoomLightGuess.Medium
    lux < DIRECT_LUX -> RoomLightGuess.BrightIndirect
    else -> RoomLightGuess.DirectSun
}

internal fun PlantFormUnits.boxLux(lux: Int) = if (inches) convert(lux.toString(), 1000, 0, 10764, 2) else lux.toString()
internal fun PlantFormUnits.boxTemperature(c: String) = if (fahrenheit) convert(c, 9, 160, 5, 1) else convert(c, 1, 0, 1, 1)

/** A stored value of a reading, written the way the box for it in the form has it. */
fun PlantFormUnits.boxText(field: String, value: String): String = when (field) {
    "lux" -> value.toIntOrNull()?.let { boxLux(it) } ?: value
    "temperatureC" -> sheetNumber(value)?.let { boxTemperature(it) } ?: value
    "time" -> value.split(':').take(2).joinToString(":") { it.padStart(2, '0') }
    else -> value
}

private fun PlantFormUnits.number(text: String, group: Boolean = false): String {
    val sign = if (text.startsWith('-')) "-" else ""
    val unsigned = text.removePrefix("-")
    val whole = unsigned.substringBefore('.')
    val formatted = if (group) whole.reversed().chunked(3).joinToString(if (danish) "." else ",").reversed() else whole
    val fraction = unsigned.substringAfter('.', "")
    return sign + formatted + (if (fraction.isEmpty()) "" else (if (danish) "," else ".") + fraction)
}

enum class RoomMeasure { Light, Temperature, Humidity }

fun RoomReadingValues.label(measure: RoomMeasure, units: PlantFormUnits): String? = with(units) {
    when (measure) {
        RoomMeasure.Light -> lux?.let {
            if (!inches) number(it.toString(), true) + " lux"
            else number(convert(it.toString(), 1000, 0, 10764, if (it < 108) 1 else 0), it >= 108) + " fc"
        }
        RoomMeasure.Temperature -> temperatureC?.let { number(boxTemperature(it)) + if (fahrenheit) " °F" else " °C" }
        RoomMeasure.Humidity -> humidity?.let { "$it%" }
    }
}

fun RoomReadingValues.labels(units: PlantFormUnits): List<String> = RoomMeasure.entries.mapNotNull { label(it, units) }
