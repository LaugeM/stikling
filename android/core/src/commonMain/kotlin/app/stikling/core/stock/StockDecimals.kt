package app.stikling.core.stock

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

private val number = Regex("""(-?)(0|[1-9][0-9]*)(?:\.([0-9]+))?(?:[eE]([+-]?[0-9]+))?""")
private const val MAX_DECIMAL = "79228162514264337593543950335"

/** Read an exact decimal without losing cents at large values or changing the input's stored scale. */
internal fun decimalParts(element: JsonElement?): String? {
    if (element == null || element == JsonNull) return null
    require(element is JsonPrimitive && !element.isString) { "A stock amount must be a JSON number." }
    val parts = requireNotNull(number.matchEntire(element.content)) { "Invalid decimal." }.groupValues
    val whole = parts[2]
    val fraction = parts[3]
    val digits = whole + fraction
    if (digits.all { it == '0' }) return "0"
    val shift = if (parts[4].isEmpty()) 0 else requireNotNull(parts[4].toIntOrNull())
    val point = whole.length.toLong() + shift
    val first = digits.indexOfFirst { it != '0' }
    val last = digits.indexOfLast { it != '0' }
    require(point - first <= 29 && last - point < 28) { "The number cannot be represented exactly as a .NET decimal." }
    val trimmed = digits.substring(first,last + 1)
    val pos = (point - first).toInt()
    val decimal = when {
        pos <= 0 -> "0." + "0".repeat(-pos) + trimmed
        pos >= trimmed.length -> trimmed + "0".repeat(pos - trimmed.length)
        else -> trimmed.substring(0,pos) + "." + trimmed.substring(pos)
    }
    val mantissa = decimal.replace(".","").trimStart('0')
    require(mantissa.length < 29 || mantissa.length == 29 && mantissa <= MAX_DECIMAL)
    return parts[1] + decimal
}

private val storedNumber = Regex("""([+-]?)([0-9]*)(?:\.([0-9]*))?(?:[eE]([+-]?[0-9]+))?""")

/** The web reader accepts decimal strings. Round its 96-bit coefficient in base ten, never through Double. */
internal fun storedDecimal(value: JsonElement?): String? {
    if (value == null || value == JsonNull) return null
    require(value is JsonPrimitive)
    val m = requireNotNull(storedNumber.matchEntire(value.content)) { "Invalid stored decimal." }.groupValues
    val digits = m[2] + m[3]
    require(digits.isNotEmpty())
    val first = digits.indexOfFirst { it != '0' }
    if (first < 0) return "0"
    val shift = if (m[4].isEmpty()) 0 else requireNotNull(m[4].toIntOrNull())
    val point = m[2].length.toLong() - first + shift
    require(point <= 29) { "The stored amount is too large." }
    if (point < -28) return "0"
    val significant = digits.substring(first)
    for (scale in minOf(28, (significant.length.toLong() - point).coerceAtLeast(0L).toInt()) downTo 0) {
        val cut = point.toInt() + scale
        if (cut > 29) continue
        var coefficient = if (cut <= 0) "0" else significant.take(cut).padEnd(cut, '0')
        val next = significant.getOrNull(cut) ?: '0'
        if (next > '5' || (next == '5' && (coefficient.last().digitToInt() % 2 == 1 ||
                significant.drop(cut + 1).any { it != '0' }))) {
            val digitsOut = coefficient.toCharArray()
            var i = digitsOut.lastIndex
            while (i >= 0 && digitsOut[i] == '9') { digitsOut[i] = '0'; i-- }
            if (i >= 0) digitsOut[i] = (digitsOut[i].digitToInt() + 1).digitToChar()
            coefficient = (if (i < 0) "1" else "") + digitsOut.concatToString()
        }
        if (coefficient.length > 29 || coefficient.length == 29 && coefficient > MAX_DECIMAL) continue
        if (coefficient == "0") return "0"
        val padded = coefficient.padStart(scale + 1, '0')
        val canonical = if (scale == 0) padded else
            (padded.dropLast(scale) + "." + padded.takeLast(scale)).trimEnd('0').trimEnd('.')
        return (if (m[1] == "-") "-" else "") + canonical
    }
    throw IllegalArgumentException("The stored amount is too large.")
}

internal fun positiveOrZero(value: JsonElement?) {
    require(decimalParts(value)?.startsWith('-') != true) { "A price or amount cannot be negative." }
}

internal fun compareDecimal(a: String, b: String): Int {
    val ai = a.substringBefore('.'); val bi = b.substringBefore('.')
    if (ai.length != bi.length) return ai.length.compareTo(bi.length)
    if (ai != bi) return ai.compareTo(bi)
    val af = a.substringAfter('.', ""); val bf = b.substringAfter('.', "")
    val places = maxOf(af.length,bf.length)
    return af.padEnd(places,'0').compareTo(bf.padEnd(places,'0'))
}

/** Two numbers that aren't below zero. */
internal fun addDecimal(a: String, b: String): String {
    val scale = maxOf(a.substringAfter('.', "").length, b.substringAfter('.', "").length)
    fun digits(value: String) = value.substringBefore('.') + value.substringAfter('.', "").padEnd(scale, '0')
    val length = maxOf(digits(a).length, digits(b).length) + 1
    val x = digits(a).padStart(length, '0')
    val y = digits(b).padStart(length, '0')
    val sum = CharArray(length)
    var carry = 0
    for (i in length - 1 downTo 0) {
        val digit = x[i].digitToInt() + y[i].digitToInt() + carry
        sum[i] = (digit % 10).digitToChar()
        carry = digit / 10
    }
    val all = sum.concatToString()
    val whole = all.dropLast(scale).trimStart('0').ifEmpty { "0" }
    val fraction = all.takeLast(scale).trimEnd('0')
    return if (fraction.isEmpty()) whole else "$whole.$fraction"
}

internal fun timesFive(value: String): String {
    val scale = value.substringAfter('.', "").length
    val digits = value.replace(".","")
    var carry = 0
    val reversed = buildString {
        for (c in digits.reversed()) {
            val result = c.digitToInt() * 5 + carry
            append((result % 10).digitToChar())
            carry = result / 10
        }
        if (carry != 0) append(carry)
    }
    val product = reversed.reversed().padStart(scale + 1,'0')
    return if (scale == 0) product else (product.dropLast(scale) + "." + product.takeLast(scale)).trimEnd('0').trimEnd('.')
}


/** Pot.Size uses invariant centimetres with at most two fractional digits. */
internal fun roundedSize(value: String): String {
    val negative = value.startsWith('-')
    val unsigned = value.removePrefix("-")
    val fraction = unsigned.substringAfter('.', "").padEnd(3,'0')
    val digits = (unsigned.substringBefore('.') + fraction.take(2)).toCharArray()
    var carry = if (fraction[2] >= '5') 1 else 0
    for (i in digits.lastIndex downTo 0) {
        if (carry == 0) break
        val n = digits[i].digitToInt() + carry
        digits[i] = (n % 10).digitToChar()
        carry = n / 10
    }
    val rounded = (if (carry != 0) "1" else "") + digits.concatToString()
    val shown = (rounded.dropLast(2) + "." + rounded.takeLast(2)).trimEnd('0').trimEnd('.')
    return if (negative && shown != "0") "-" + shown else shown
}
