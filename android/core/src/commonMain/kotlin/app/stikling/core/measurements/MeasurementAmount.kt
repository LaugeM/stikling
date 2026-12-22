package app.stikling.core.measurements

import app.stikling.core.sync.wireJson
import kotlinx.serialization.json.JsonPrimitive

/** An exact System.Decimal measurement. No conversion to binary floating point takes place. */
internal class MeasurementAmount private constructor(val negative: Boolean, val whole: String, val fraction: String) {
    val display: String get() = (if (negative) "-" else "") + whole + fraction.trimEnd('0').let { if (it.isEmpty()) "" else ".$it" }
    val json: JsonPrimitive get() = wireJson.parseToJsonElement((if (negative) "-" else "") + whole +
        if (fraction.isEmpty()) "" else ".$fraction") as JsonPrimitive

    /** Lengths are rounded before checking for negativity, exactly as they are in Core. */
    fun forUnit(length: Boolean): MeasurementAmount {
        if (!length || fraction.length <= 1) {
            require(!negative && (length || fraction.all { it == '0' })) { "The count or length is invalid." }
            return this
        }
        var magnitude = whole + fraction[0]
        if (fraction[1] >= '5') {
            val zeros = magnitude.takeLastWhile { it == '9' }.length
            val prefix = magnitude.dropLast(zeros)
            magnitude = (if (prefix.isEmpty()) "1" else prefix.dropLast(1) + (prefix.last() + 1)) + "0".repeat(zeros)
        }
        require(!negative || magnitude.all { it == '0' }) { "The length is negative." }
        return MeasurementAmount(false, magnitude.dropLast(1).trimStart('0').ifEmpty { "0" }, magnitude.last().toString())
    }

    companion object {
        private val digits = Regex("""(-?)(0|[1-9][0-9]*)(?:\.([0-9]+))?(?:[eE]([+-]?[0-9]+))?""")
        private const val MAX = "79228162514264337593543950335"

        fun read(raw: JsonPrimitive): MeasurementAmount {
            require(!raw.isString) { "A measurement must be a JSON number." }
            return parse(raw.content)
        }

        // Web number handling accepts invariant decimal strings on persisted records.
        fun readStored(raw: JsonPrimitive): MeasurementAmount {
            if (!raw.isString) return read(raw)
            val (sign, left, right, exp) = requireNotNull(quoted.matchEntire(raw.content)).destructured
            require(left.isNotEmpty() || right.isNotEmpty()) { "A stored decimal needs digits." }
            return parse((if (sign == "-") "-" else "") + left.trimStart('0').ifEmpty { "0" } +
                (if (right.isEmpty()) "" else ".$right") + exp)
        }

        private val quoted = Regex("""([+-]?)([0-9]*)(?:\.([0-9]*))?([eE][+-]?[0-9]+)?""")
        private fun parse(text: String): MeasurementAmount {
            val (sign, left, right, power) = requireNotNull(digits.matchEntire(text)).destructured
            val exponent = if (power.isEmpty()) 0 else requireNotNull(power.toIntOrNull())
            require(exponent in -1000..1000 && left.length + right.length <= 1100)
            val all = left + right
            val point = left.length + exponent
            val whole = ((if (point <= 0) "" else all.take(point)) + "0".repeat((point - all.length).coerceAtLeast(0)))
                .trimStart('0').ifEmpty { "0" }
            var fraction = "0".repeat((-point).coerceAtLeast(0)) + all.drop(point.coerceAtLeast(0))
            fun coefficient() = (whole + fraction).trimStart('0').ifEmpty { "0" }
            fun fits() = coefficient().let { it.length < MAX.length || it.length == MAX.length && it <= MAX }
            while ((fraction.length > 28 || !fits()) && fraction.endsWith('0')) fraction = fraction.dropLast(1)
            require(fraction.length <= 28 && fits()) { "The number cannot be represented exactly as a decimal." }
            return MeasurementAmount(sign == "-" && coefficient() != "0", whole, fraction)
        }
    }
}
