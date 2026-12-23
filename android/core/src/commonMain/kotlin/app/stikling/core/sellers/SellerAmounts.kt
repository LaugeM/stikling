package app.stikling.core.sellers

import app.stikling.core.stock.roundedSize

/** Sums the stored base-ten prices rather than passing money through binary floating point. */
internal fun sellerMoney(prices: List<String>): Pair<String, String?> {
    if (prices.isEmpty()) return "0" to null
    val scale = prices.maxOf { it.substringAfter('.', "").length }.coerceAtLeast(3)
    fun digits(s: String) = (s.substringBefore('.') + s.substringAfter('.', "").padEnd(scale,'0')).trimStart('0').ifEmpty { "0" }
    fun cmp(a: String, b: String) = a.length.compareTo(b.length).takeIf { it != 0 } ?: a.compareTo(b)
    fun combine(a: String,b: String, subtract: Boolean): String {
        var carry = 0
        val out = buildString {
            for (i in 1..maxOf(a.length,b.length)) {
                val x = a.getOrNull(a.length-i)?.digitToInt() ?: 0
                val y = b.getOrNull(b.length-i)?.digitToInt() ?: 0
                val n = x + (if (subtract) -y else y) + carry
                append(((n+10)%10).digitToChar())
                carry = if (n<0) -1 else if (n>9) 1 else 0
            }
            if (carry == 1) append('1')
        }
        return out.reversed().trimStart('0').ifEmpty { "0" }
    }
    var total = "0"
    var negative = false
    for (p in prices) {
        val n = p.startsWith('-')
        val d = digits(p.removePrefix("-"))
        if (negative == n) total = combine(total,d,false)
        else if (cmp(total,d)>=0) total = combine(total,d,true)
        else { total = combine(d,total,true); negative = n }
    }
    fun place(d: String): String {
        val padded = d.padStart(scale+1,'0')
        return (if (negative && d.any { it != '0' }) "-" else "") + padded.dropLast(scale) + "." + padded.takeLast(scale)
    }
    var rem = 0L
    val div = buildString {
        for (c in total) {
            val n = rem*10+c.digitToInt()
            append((n/prices.size).toInt().digitToChar())
            rem = n%prices.size
        }
    }
    return roundedSize(place(total)) to roundedSize(place(div))
}
