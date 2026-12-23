package app.stikling.core.orders

import app.stikling.core.stock.storedDecimal
import kotlinx.serialization.json.JsonPrimitive

/** Decimal totals never pass through floating point, including when a displayed shipping share repeats. */
internal object OrderPageAmounts {
    private fun canonical(digits: String, scale: Int, negative: Boolean): String {
        val p = digits.padStart(scale + 1, '0')
        val s = (if (scale == 0) p else p.dropLast(scale) + "." + p.takeLast(scale))
        return requireNotNull(storedDecimal(JsonPrimitive((if (negative) "-" else "") + s)))
    }

    fun add(a: String, b: String): String {
        val scale = maxOf(a.substringAfter('.', "").length, b.substringAfter('.', "").length)
        fun digits(s: String) = s.removePrefix("-").substringBefore('.') + s.substringAfter('.', "").padEnd(scale, '0')
        var x = digits(a)
        var y = digits(b)
        val len = maxOf(x.length, y.length)
        x = x.padStart(len, '0')
        y = y.padStart(len, '0')
        val same = a.startsWith('-') == b.startsWith('-')
        val high = maxOf(x, y)
        val low = minOf(x, y)
        var carry = 0
        val out = buildString {
            for (p in len - 1 downTo 0) {
                val n = high[p].digitToInt() + (if (same) low[p].digitToInt() else -low[p].digitToInt()) + carry
                append(((n + 10) % 10).digitToChar())
                carry = if (n < 0) -1 else n / 10
            }
            if (carry != 0) append('1')
        }.reversed()
        return canonical(out, scale, (if (x >= y) a else b).startsWith('-'))
    }

    fun share(amount: String, n: Int): String {
        require(n > 0 && !amount.startsWith('-'))
        val digits = amount.replace(".", "")
        val baseScale = amount.substringAfter('.', "").length
        var rem = 0L
        fun next(d: Int): Char {
            val value = rem * 10 + d
            rem = value % n
            return (value / n).toInt().digitToChar()
        }
        val quotient = buildString {
            for (c in digits) append(next(c.digitToInt()))
            // One extra digit plus a sticky digit give storedDecimal everything needed for ties to even.
            repeat(29 - baseScale) { append(next(0)) }
            append(if (rem != 0L) '1' else '0')
        }
        return canonical(quotient, 30, false)
    }
}
