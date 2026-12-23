package app.stikling.core.propagations

import app.stikling.core.stock.storedDecimal
import app.stikling.core.sync.wireJson
import kotlinx.serialization.json.*

/** System.Decimal retains trailing decimal places when it serializes a newly constructed history entry. */
internal fun outcomeDecimal(token:JsonElement?):JsonElement? {
    val n = storedDecimal(token) ?: return null
    val raw = token!!.jsonPrimitive.content.lowercase()
    val scale = raw.substringBefore('e').substringAfter('.',"").length.toLong() -
        raw.substringAfter('e',"0").toInt().toLong()
    val fraction = n.substringAfter('.',"")
    val wanted = maxOf(scale.coerceIn(0,28).toInt(),fraction.length)
    val whole = n.substringBefore('.')
    for (length in wanted downTo fraction.length) {
        val frac = fraction.padEnd(length,'0')
        val coeff = (whole.removePrefix("-")+frac).trimStart('0')
        if (coeff.length < 29 || coeff.length == 29 && coeff <= "79228162514264337593543950335") {
            return wireJson.parseToJsonElement(if(length == 0) whole else whole+"."+frac)
        }
    }
    throw IllegalArgumentException("The amount is outside decimal range.")
}
