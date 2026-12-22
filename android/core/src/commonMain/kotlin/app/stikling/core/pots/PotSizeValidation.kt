package app.stikling.core.pots

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Pot.Validate compares decimal measurements. A Double would accept a rim just too large (or
// reject one just small enough) when two measurements differ beyond its precision.
private data class Measurement(val digits: String, val scale: Int) : Comparable<Measurement> {
    override fun compareTo(other: Measurement): Int {
        val places = maxOf(scale, other.scale)
        val a = digits + "0".repeat(places - scale)
        val b = other.digits + "0".repeat(places - other.scale)
        return a.length.compareTo(b.length).takeIf { it != 0 } ?: a.compareTo(b)
    }

    // One fifth is twice the coefficient with one extra decimal place.
    fun fifth(): Measurement {
        var carry = 0
        val twice = buildString {
            for (c in digits.reversed()) {
                val n = 2 * c.digitToInt() + carry
                append(n % 10)
                carry = n / 10
            }
            if (carry != 0) append(carry)
        }.reversed()
        return pack(twice, scale + 1)
    }

    companion object {
        private const val max = "79228162514264337593543950335"
        private val decimal = Regex("""([+-]?)([0-9]*)(?:\.([0-9]*))?(?:[eE]([+-]?[0-9]+))?""")

        fun positive(text: String): Measurement {
            val m = requireNotNull(decimal.matchEntire(text)) { "Cannot read the pot measurement." }
            require(m.groupValues[1] != "-") { "A set measurement must be positive." }
            val fraction = m.groupValues[3]
            val raw = (m.groupValues[2] + fraction).trimStart('0')
            require(raw.isNotEmpty()) { "A set measurement must be positive." }
            val exponent = m.groupValues[4].let { if (it.isEmpty()) 0 else requireNotNull(it.toIntOrNull()) }
            val scale = fraction.length.toLong() - exponent
            require(scale >= -29 && scale <= raw.length + 28L) { "Measurement is outside the decimal range." }
            return pack(raw, scale.toInt()).also { require(it.digits != "0") { "A set measurement must be positive." } }
        }

        private fun pack(raw: String, scale: Int): Measurement {
            if (scale < 0) return pack(raw + "0".repeat(-scale), 0)
            var drop = maxOf(0, raw.length - 29, scale - 28)
            while (true) {
                require(drop <= scale) { "Measurement is outside the decimal range." }
                val split = raw.length - drop
                var fixed = if (split > 0) raw.take(split) else "0"
                if (drop > 0 && split >= 0) {
                    val discarded = raw[split]
                    if (discarded > '5' || (discarded == '5' &&
                            (raw.substring(split + 1).any { it != '0' } || fixed.last().digitToInt() % 2 == 1))) {
                        val base = fixed.trimEnd('9')
                        fixed = (if (base.isEmpty()) "1" else base.dropLast(1) + (base.last().digitToInt() + 1)) +
                            "0".repeat(fixed.length - base.length)
                    }
                }
                if (fixed.length < max.length || fixed.length == max.length && fixed <= max)
                    return Measurement(fixed, scale - drop)
                drop++
            }
        }
    }
}

internal fun validateSizes(pot: JsonObject) {
    fun size(key: String) = pot.storedValue(key)?.takeUnless { it == JsonNull }?.let {
        require(it is JsonPrimitive)
        Measurement.positive(it.content)
    }
    val top = size("topCm")
    val bottom = size("bottomCm")
    size("heightCm")
    val twoWalls = size("rimMm")?.fifth()
    require(top == null || bottom == null || bottom <= top) { "The bottom cannot be wider than the top." }
    require(top == null || twoWalls == null || twoWalls.digits == "0" || twoWalls < top) { "The rim leaves no usable opening." }
}
