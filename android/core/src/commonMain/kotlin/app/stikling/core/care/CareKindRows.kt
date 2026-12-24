package app.stikling.core.care

import app.stikling.core.storage.webField
import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.MIN_DAY
import app.stikling.core.stock.storedDecimal
import app.stikling.core.sync.timestamp
import app.stikling.core.today.*
import io.ktor.util.sha1
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*
import kotlin.uuid.Uuid

private enum class DoseUnit { Millilitres, Grams, Drops }
private enum class WaterUnit { Litres, Millilitres }

private val signedInteger = Regex("[+-]?[0-9]+")
private fun String.asciiInt(): Int? = takeIf(signedInteger::matches)?.toIntOrNull()

// The web enum converter also accepts an Int32 that is not a named value.
// Use its actual number for comparisons rather than falling back to an existing kind.
internal inline fun <reified E : Enum<E>> JsonObject.enumCode(key: String, nullable: Boolean = true): Int? {
    val value = webField(key) ?: return null
    if (value == JsonNull && nullable) return null
    require(value is JsonPrimitive && value != JsonNull)
    val text = value.content.trim()
    text.asciiInt()?.let { return it }
    require(value.isString)
    val members = enumValues<E>()
    return text.split(',').fold(0) { bits, token ->
        // The JSON converter keeps the bitwise combination even if it has no enum name.
        val name = token.trim()
        bits or requireNotNull(members.find { it.name.equals(name,ignoreCase = true) }).ordinal
    }
}

internal fun JsonObject.flag(key: String): Boolean {
    if (webField(key) == null) return false
    return requireNotNull(bool(key))
}

private fun JsonObject.integer(key: String): Int? {
    val value = webField(key)?.takeUnless { it == JsonNull } ?: return null
    require(value is JsonPrimitive)
    return requireNotNull(value.content.asciiInt())
}

// Validate against decoded fields, but never write these decoded doses back to the row:
// extension fields, original decimal precision and quoted numbers all stay in the original.
private fun JsonObject.dosesForValidation(): List<JsonObject> {
    val raw = webField("products") ?: return emptyList()
    require(raw is JsonArray)
    return raw.map { element ->
        val d = requireNotNull(element as? JsonObject)
        d.idAt("productId")
        d.enumCode<DoseUnit>("unit",false)
        d.enumCode<WaterUnit>("perUnit",false)
        buildJsonObject {
            put("name",d.text("name").orEmpty())
            put("amount",JsonPrimitive(storedDecimal(d.webField("amount"))))
            put("per",if (d.webField("per") == null) "1" else requireNotNull(storedDecimal(d.webField("per"))))
        }
    }
}

internal fun JsonObject.asReclassifiedEntry(c: WriteContext, newKind: CareKind): PlantCareEntry {
    idAt("createdBy")
    text("outerPotEmptiedAt")?.let { requireNotNull(timestamp(it,c.zone)) }
    val day = if (webField("occurredOn") == null) MIN_DAY else LocalDate.parse(requireNotNull(text("occurredOn")))
    require(day.year in 1..9999)
    val rawUnit = webField("harvestUnit") as? JsonPrimitive
    val harvest = rawUnit?.takeIf { it.isString }?.let { DotNetEnum.parse(it.content,HarvestUnit.entries) }
    return PlantCareEntry(day,newKind,integer("moisture"),dosesForValidation(),idAt("feedId"),text("feedName"),
        storedDecimal(webField("waterLitres")),storedDecimal(webField("ec")),storedDecimal(webField("ph")),
        idAt("ownKindId"),text("ownKindName"),integer("reservoirLevel"),storedDecimal(webField("harvestAmount")),
        harvest,text("notes"))
}

internal fun careNameId(name: String): String {
    // The existing measurement and pot ids have other namespaces. This one belongs to OwnCareKind.
    val ns = Uuid.parse("b1e4a7d2-5c39-4f86-a0d1-7e92c3f58b64")
    val lower = name.split('İ').joinToString("İ", transform = DotNetText::lower)
    val digest = sha1(ns.toByteArray() + lower.encodeToByteArray()).copyOf(16)
    digest[6] = (digest[6].toInt() and 15 or 0x50).toByte()
    digest[8] = (digest[8].toInt() and 63 or 0x80).toByte()
    return Uuid.fromByteArray(digest).toString()
}
