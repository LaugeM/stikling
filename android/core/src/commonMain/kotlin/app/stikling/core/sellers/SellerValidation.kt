package app.stikling.core.sellers

import app.stikling.core.model.*
import app.stikling.core.plantform.*
import app.stikling.core.stock.storedDecimal
import kotlinx.serialization.json.*

private fun names(entries: List<Enum<*>>) = entries.map { it.name }

private val plantChoices = mapOf(
    "origin" to names(PlantOriginName.entries), "status" to names(PlantStatus.entries),
    "medium" to names(GrowingMedium.entries), "transitionTo" to names(GrowingMedium.entries),
    "potsTaken" to names(PotsTakenName.entries), "light" to names(LightName.entries),
    "likesLight" to names(LightName.entries), "likesWater" to names(WaterNeedName.entries),
    "likesHumidity" to names(HumidityName.entries), "growingSeason" to names(SeasonName.entries),
    "restHow" to names(RestName.entries), "outerPotWatering" to names(PotWateringName.entries),
    "waterBy" to names(WaterMethodName.entries), "spare" to names(SpareName.entries),
)
private val batchChoices = mapOf(
    "type" to names(PropagationType.entries), "stage" to names(PropagationStage.entries),
    "medium" to names(GrowingMedium.entries),
)
private val plantDecimals = listOf("pricePaid", "soldPrice", "reservoirFillCm", "lowestTemperature")
    .associateBy(DotNetText::ignoreCaseKey)
private val batchDecimals = listOf("cormSizeMm").associateBy(DotNetText::ignoreCaseKey)

// The strict web converter accepts case-insensitive names and Int32 values, including future values.
// A future number gets an equivalent value for *validation only*. It is never written to the raw record.
private fun enumView(key: String, token: JsonElement, options: List<String>): String {
    require(token is JsonPrimitive)
    val raw = DotNetText.trim(token.content)
    val index = raw.toIntOrNull() ?: run {
        require(token.isString)
        raw.split(',').fold(0) { bits, part ->
            val n = options.indexOfFirst { it.equals(DotNetText.trim(part), ignoreCase = true) }
            require(n >= 0) { "Unreadable enum: $key." }
            bits or n
        }
    }
    return options.getOrNull(index) ?: when (key) {
        "origin" -> "Unknown"
        "status" -> "Died" // Neither active nor sold/given away.
        "potsTaken" -> "Inner" // Not None.
        "medium", "transitionTo" -> "Other" // Not a water-change medium.
        else -> options.first()
    }
}

/** Decode only the enum columns. Other scalar validation belongs to the calling operation. */
internal fun sellerPlantEnumView(key: String, value: JsonElement): JsonElement =
    if (value == JsonNull) value else plantChoices[key]?.let { JsonPrimitive(enumView(key, value, it)) } ?: value

internal fun sellerPlantOrigin(token: JsonElement): PlantOriginName =
    PlantOriginName.valueOf(enumView("origin", token, plantChoices.getValue("origin")))

// Use a disposable view only for the existing validation rules. Edits always target the original row.
internal fun sellerValidationView(raw: JsonObject, plant: Boolean): JsonObject {
    val choices = if (plant) plantChoices else batchChoices
    val decimals = if (plant) plantDecimals else batchDecimals
    return JsonObject(raw.entries.associate { (name, value) ->
        // Validate each token but retain only the last spelling in the disposable view, as on the web.
        val decimal = decimals[DotNetText.ignoreCaseKey(name)]
        val key = decimal ?: name
        val options = choices[key]
        key to when {
            value == JsonNull -> value
            options != null -> JsonPrimitive(enumView(key, value, options))
            decimal != null -> {
                require(value is JsonPrimitive) { "Unreadable decimal: $key." }
                // Web deserialization accepts a quoted decimal. Validate a copy and keep the raw price on the plant.
                val numeric = if (value.isString) requireNotNull(storedDecimal(value)) else value.content
                JsonPrimitive(validationMagnitude(numeric))
            }
            else -> value
        }
    })
}

private const val maxCoefficient = "79228162514264337593543950335"
private val numberShape = Regex("""(-?)(0|[1-9][0-9]*)(?:\.([0-9]+))?(?:[eE]([+-]?[0-9]+))?""")

// Decode System.Decimal: a 96-bit coefficient and at most 28 decimal places. Round once, to even.
// The validation rules only compare with zero and with integer magnitude limits (at most 200).
// Rounding magnitude *up* after decimal decoding preserves those comparisons without a Double.
private fun validationMagnitude(token: String): Int {
    val parts = requireNotNull(numberShape.matchEntire(token)) { "Unreadable decimal." }.groupValues
    val fraction = parts[3]
    val digits = (parts[2] + fraction).trimStart('0')
    if (digits.isEmpty()) return 0
    val expText = parts[4]
    val exponent = if (expText.isEmpty()) 0L else expText.toLongOrNull()?.coerceIn(-10000000000L, 10000000000L)
        ?: if (expText.startsWith('-')) -10000000000L else 10000000000L
    val point = digits.length.toLong() - fraction.length + exponent
    if (point < -28) return 0
    require(point <= 29) { "Decimal is too large." }
    val pos = point.toInt()
    var scale = minOf((digits.length.toLong() - pos).coerceIn(0, 28).toInt(), 29 - pos)
    while (true) {
        val keep = pos + scale
        val prefix = digits.take(keep).padEnd(keep, '0')
        val next = digits.getOrNull(keep)
        val roundUp = next != null && (next > '5' || next == '5' &&
            (digits.hasNonZeroFrom(keep + 1) || (prefix.lastOrNull()?.digitToInt() ?: 0) % 2 == 1))
        val coeff = if (roundUp) increment(prefix) else prefix.ifEmpty { "0" }
        if (coeff.length < 29 || coeff.length == 29 && coeff <= maxCoefficient) {
            val wholeDigits = (coeff.length - scale).coerceAtLeast(0)
            val whole = coeff.take(wholeDigits).take(4).toIntOrNull() ?: 0
            val magnitude = whole + if (coeff.hasNonZeroFrom(wholeDigits)) 1 else 0
            return if (parts[1] == "-") -magnitude else magnitude
        }
        require(scale > 0) { "Decimal is too large." }
        scale-- // Round from the original digits again, not from an already rounded value.
    }
}

private fun String.hasNonZeroFrom(from: Int): Boolean = (from until length).any { this[it] != '0' }

private fun increment(value: String): String {
    val last = value.indexOfLast { it != '9' }
    return if (last < 0) "1" + "0".repeat(value.length)
        else value.take(last) + (value[last].digitToInt() + 1) + "0".repeat(value.length - last - 1)
}
