package app.stikling.core.fields

import app.stikling.core.model.DotNetText
import app.stikling.core.today.compareNames
import kotlinx.datetime.LocalDate

enum class FieldKind { Text, Number, Date, Choice }

/** Culture-sensitive matching and sorting use the language of the current collection view. */
internal class FieldNames(private val danish: Boolean) {
    private fun expansions(text: String) = text.count { it in "ßẞÆæŒœĲĳ" }
    // ICU treats the micro sign like Greek mu and Danish double-a like ring-a at secondary strength.
    // Feed the same spellings to the JVM and JS collators without changing what is stored.
    private val danishDoubleA = Regex("aa|Aa|AA")
    private fun collationInput(text: String): String {
        val folded = text.replace('µ', 'μ').replace('Μ', 'μ')
        return if (!danish) folded else folded.replace(danishDoubleA, "å")
    }

    private fun compare(a: String, b: String) = compareNames(collationInput(a), collationInput(b), danish)
    fun equal(a: String, b: String): Boolean {
        val x = DotNetText.trim(a)
        val y = DotNetText.trim(b)
        return expansions(x) == expansions(y) && compare(x, y) == 0
    }

    fun distinct(values: List<String>): List<String> = buildList {
        for (value in values) if (none { equal(it, value) }) add(value)
    }

    fun sorted(values: List<String>): List<String> = values.sortedWith(::compare)

    fun join(lines: List<String>, choices: List<String>): String? {
        val clean = distinct(lines.map(DotNetText::trim).filter(String::isNotEmpty))
        return clean.sortedBy { pick ->
            choices.indexOfFirst { equal(it, pick) }.let { if (it < 0) Int.MAX_VALUE else it }
        }.joinToString("\n").ifEmpty { null }
    }
}

/** Values are stored as text, exactly as they are on the web. Empty input clears the field. */
object FieldValues {
    private const val decimalMax = "79228162514264337593543950335"
    private val domainEndings = "com net org dk de uk se no fi nl fr es it pl be at ch eu us ca au nz io co me tv app shop store info biz online site blog xyz dev gl is".split(' ').toSet()
    private val label = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?")
    internal fun picks(text: String) = text.split('\n').map(DotNetText::trim).filter(String::isNotEmpty)

    fun normalize(kind: FieldKind, choices: List<String>, isLink: Boolean, several: Boolean,
                  input: String?, danish: Boolean = false): String? {
        val text = DotNetText.trim(input.orEmpty()).ifEmpty { return null }
        val value = when {
            kind == FieldKind.Choice && several -> FieldNames(danish).join(picks(text), choices) ?: return null
            kind == FieldKind.Text && isLink -> {
                val host = text.takeWhile { it !in "/?#" }
                val parts = host.split('.')
                val tail = parts.last()
                if (':' !in text && text.none(DotNetText::isWhiteSpace) && parts.size >= 2 &&
                    parts.all(label::matches) && tail.length >= 2 && tail.all { it in 'a'..'z' || it in 'A'..'Z' } &&
                    (parts.first().equals("www", true) || tail.lowercase() in domainEndings || host.length < text.length))
                    "https://" + text else text
            }
            kind == FieldKind.Date -> {
                require(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(text) && !text.startsWith("0000"))
                require(runCatching { LocalDate.parse(text) }.isSuccess)
                text
            }
            kind == FieldKind.Number -> return decimal(text)
            else -> text
        }
        require(value.length <= 200) { "A field value is too long." }
        return value
    }

    // JSON numbers and quoted numbers use the web reader's invariant decimal representation. The
    // decimal point is shifted before precision is rounded: an exponent must not turn a large or
    // near-boundary decimal into a misleading binary floating-point value.
    private val wireNumber = Regex("""([+-]?)([0-9]+)(?:\.([0-9]+))?(?:[eE]([+-]?[0-9]+))?""")

    internal fun storedDecimal(input: String): String {
        val m = requireNotNull(wireNumber.matchEntire(input)) { "The stored decimal cannot be read." }
        val (sign, whole, fraction, power) = m.destructured
        val digits = (whole + fraction).trimStart('0')
        if (digits.isEmpty()) return "0"
        val exponent = power.ifEmpty { "0" }.toLongOrNull() ?: if (power.startsWith('-')) return "0"
            else throw IllegalArgumentException("The stored decimal is out of range.")
        if (exponent > input.length.toLong() + 30) throw IllegalArgumentException("The stored decimal is out of range.")
        if (exponent < -input.length.toLong() - 30) return "0"
        val point = digits.length.toLong() - fraction.length + exponent
        require(point <= 29) { "The stored decimal is out of range." }
        if (point < -28) return "0"
        val at = point.toInt()
        val plain = when {
            at <= 0 -> "0." + "0".repeat(-at) + digits
            at >= digits.length -> digits + "0".repeat(at - digits.length)
            else -> digits.substring(0, at) + "." + digits.substring(at)
        }
        return decimal(sign + plain, places = 28)
    }

    internal fun magnitudeAtMost(value: String, limit: Int): Boolean {
        val magnitude = value.removePrefix("-")
        val integer = magnitude.substringBefore('.')
        val bound = limit.toString()
        return integer.length < bound.length || integer.length == bound.length &&
            (integer < bound || integer == bound && '.' !in magnitude)
    }

    // Decimal.TryParse rounds to an even final digit when the 96-bit coefficient or scale cannot fit.
    // The following custom display format 0.#### rounds a half away from zero. Never use Double here.
    private fun decimal(input: String, places: Int = 4): String {
        val text = input.trimEnd('\u0000').replace(',', '.')
        val negative = text.startsWith('-')
        val unsigned = text.removePrefix(if (negative) "-" else "+")
        val split = unsigned.indexOf('.')
        val whole = unsigned.substring(0, if (split < 0) unsigned.length else split)
        val fraction = if (split < 0) "" else unsigned.substring(split + 1)
        require(whole.isNotEmpty() || fraction.isNotEmpty())
        require(whole.all { it in '0'..'9' } && fraction.all { it in '0'..'9' })
        val significant = whole.trimStart('0')
        require(significant.length <= decimalMax.length)
        var scale = minOf(fraction.length, 28, decimalMax.length - significant.length)
        fun rounded(keep: String, rest: String, even: Boolean): String {
            val digits = keep.trimStart('0').ifEmpty { "0" }
            val next = rest.firstOrNull() ?: return digits
            if (next < '5' || (even && next == '5' && digits.last().digitToInt() % 2 == 0 &&
                        rest.drop(1).all { it == '0' })) return digits
            val last = digits.indexOfLast { it != '9' }
            return if (last == -1) "1" + "0".repeat(digits.length)
                else digits.take(last) + (digits[last] + 1) + "0".repeat(digits.lastIndex - last)
        }
        var coefficient: String
        while (true) {
            coefficient = rounded(significant + fraction.take(scale), fraction.drop(scale), true)
            if (coefficient.length < decimalMax.length || coefficient.length == decimalMax.length && coefficient <= decimalMax) break
            require(scale > 0) { "The number is outside the decimal range." }
            scale--
        }
        if (scale > places) {
            val padded = coefficient.padStart(scale + 1, '0')
            coefficient = rounded(padded.dropLast(scale - places), padded.takeLast(scale - places), false)
            scale = places
        }
        val padded = coefficient.padStart(scale + 1, '0')
        val tail = padded.takeLast(scale).trimEnd('0')
        return (if (negative && coefficient != "0") "-" else "") + padded.dropLast(scale) + if (tail.isEmpty()) "" else "." + tail
    }
}
