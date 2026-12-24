package app.stikling.core.feeds

import app.stikling.core.stock.addDecimal
import app.stikling.core.stock.compareDecimal
import app.stikling.core.stock.storedDecimal
import kotlinx.serialization.json.JsonPrimitive

/** Decimal arithmetic for the measured volume. Canonical strings preserve the .NET range and avoid binary rounding. */
internal object SoilNumbers {
    private fun trim(s: String) = s.trimStart('0').ifEmpty { "0" }
    private fun scale(s: String) = s.substringAfter('.', "").length
    private fun digits(s: String) = trim(s.removePrefix("-").replace(".", ""))
    private fun bound(s: String) = requireNotNull(storedDecimal(JsonPrimitive(s)))
    private fun decimal(c: String, places: Int, negative: Boolean): String {
        val n = c.padStart(places + 1, '0')
        return bound((if (negative) "-" else "") + if (places == 0) n else n.dropLast(places) + "." + n.takeLast(places))
    }
    private fun subtract(a: String, b: String): String {
        var borrow = 0
        val bPadded = b.padStart(a.length, '0')
        val result = CharArray(a.length)
        for (i in a.indices.reversed()) {
            val n = a[i] - bPadded[i] - borrow
            borrow = if (n < 0) 1 else 0
            result[i] = ((n + 10) % 10).digitToChar()
        }
        check(borrow == 0)
        return trim(result.concatToString())
    }
    fun sum(a: String, b: String): String {
        val x = a.removePrefix("-"); val y = b.removePrefix("-")
        if (a.startsWith("-") == b.startsWith("-")) return bound((if (a.startsWith("-")) "-" else "") + addDecimal(x, y))
        val s = maxOf(scale(x), scale(y))
        val left = trim(digits(x) + "0".repeat(s - scale(x))); val right = trim(digits(y) + "0".repeat(s - scale(y)))
        return if (compareDecimal(x, y) >= 0) decimal(subtract(left, right), s, a.startsWith("-"))
               else decimal(subtract(right, left), s, b.startsWith("-"))
    }
    fun times(a: String, b: String): String {
        val x = digits(a); val y = digits(b); val result = IntArray(x.length + y.length)
        for (i in x.indices.reversed()) for (j in y.indices.reversed()) {
            val n = x[i].digitToInt() * y[j].digitToInt() + result[i + j + 1]
            result[i + j + 1] = n % 10; result[i + j] += n / 10
        }
        return decimal(result.joinToString(""), scale(a) + scale(b), a.startsWith("-") != b.startsWith("-"))
    }
    fun divide(a: String, b: String): String {
        require(b != "0")
        // The extra digit and sticky remainder allow storedDecimal to choose the nearest even coefficient.
        val qScale = 29
        val power = qScale + scale(b) - scale(a)
        val numerator = digits(a) + "0".repeat(maxOf(0, power))
        val divisor = trim(digits(b) + "0".repeat(maxOf(0, -power)))
        var rem = "0"
        val quotient = buildString {
            for (c in numerator) {
                rem = trim(rem + c); var n = 0
                while (rem.length > divisor.length || rem.length == divisor.length && rem >= divisor) {
                    rem = subtract(rem, divisor); n++
                }
                append(n.digitToChar())
            }
            append(if (rem == "0") '0' else '1')
        }
        return decimal(quotient, qScale + 1, a.startsWith("-") != b.startsWith("-"))
    }
    fun round(s: String, places: Int): String {
        if (scale(s) <= places) return s
        val f = s.substringAfter('.')
        val kept = trim(s.removePrefix("-").substringBefore('.') + f.take(places))
        return decimal(if (f[places] >= '5') addDecimal(kept, "1") else kept, places, s.startsWith("-"))
    }
    fun volume(s: String): String = if (s.startsWith("-") || compareDecimal(s,"1") < 0)
        round(times(s, "1000"), 0) + " ml" else round(s, 1) + " L"
}
