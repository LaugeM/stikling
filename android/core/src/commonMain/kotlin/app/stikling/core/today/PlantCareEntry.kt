package app.stikling.core.today

import app.stikling.core.model.objectsInAnyCase
import app.stikling.core.care.CareLog
import app.stikling.core.care.CareKind
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.MIN_DAY
import app.stikling.core.model.inAnyCase
import app.stikling.core.model.timelineFields
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

enum class HarvestUnit { Grams, Pieces }

/** Decimal inputs are invariant decimal strings so a dose or a reading never passes through a Double. */
data class PlantCareEntry(
    val occurredOn: LocalDate,
    val kind: CareKind = CareKind.Watered,
    val moisture: Int? = null,
    val products: List<JsonObject> = emptyList(),
    val feedId: String? = null,
    val feedName: String? = null,
    val waterLitres: String? = null,
    val ec: String? = null,
    val ph: String? = null,
    val ownKindId: String? = null,
    val ownKindName: String? = null,
    val reservoirLevel: Int? = null,
    val harvestAmount: String? = null,
    val harvestUnit: HarvestUnit? = null,
    val notes: String? = null,
    val extra: JsonObject = JsonObject(emptyMap()),
) {
    internal fun tidy() = copy(
        notes = cleanCareText(notes),
        products = products.mapNotNull { dose ->
            val name = cleanCareText(dose["name"].string) ?: return@mapNotNull null
            JsonObject(dose + ("name" to JsonPrimitive(name)))
        },
        feedName = feedId?.let { cleanCareText(feedName) },
        ownKindName = ownKindId?.let { cleanCareText(ownKindName) },
        harvestUnit = harvestAmount?.let { harvestUnit },
        reservoirLevel = null,
        extra = JsonObject(emptyMap()),
    )

    internal fun validate(today: LocalDate) {
        require(occurredOn in MIN_DAY..today)
        if (ownKindId != null) {
            require(cleanCareText(ownKindName) != null)
            require(kind == CareKind.Rotated || kind == CareKind.Watered || kind == CareKind.Fertilised)
        }
        if (guid(ownKindId) == RESERVOIR_ID) require(reservoirLevel != null && reservoirLevel in 0..100)
        else require(reservoirLevel == null)
        if (kind == CareKind.MoistureReading) require(moisture != null && moisture in 0..10)
        else require(moisture == null)
        if (harvestAmount != null || harvestUnit != null) {
            require(kind == CareKind.Harvested && ownKindId == null && harvestUnit != null)
            require(harvestAmount != null && harvestAmount.positive())
        }
        if (kind != CareKind.Fertilised && kind != CareKind.ToppedUp) {
            require(products.isEmpty() && feedName == null && waterLitres == null && ec == null && ph == null)
        }
        require(ec == null || ec.inRange(20))
        require(ph == null || ph.inRange(14))
        require(waterLitres == null || waterLitres.positive())
        require(products.all(::validDose))
    }

    /** These are the only fields the care editor can replace. */
    internal fun corrections() = buildJsonObject {
        put("occurredOn", occurredOn.toString())
        put("moisture", JsonPrimitive(moisture))
        put("reservoirLevel", JsonPrimitive(reservoirLevel))
        put("waterLitres", waterLitres.number())
        put("ec", ec.number())
        put("ph", ph.number())
        put("harvestAmount", harvestAmount.number())
        put("harvestUnit", JsonPrimitive(harvestAmount?.let { harvestUnit?.name }))
        put("notes", JsonPrimitive(cleanCareText(notes)))
    }

    internal companion object {
        const val RESERVOIR_ID = "3271b0ba-716f-4e1d-9872-565911c5d149"

        val known = setOf(
            "createdBy", "plantId", "occurredOn", "kind", "moisture", "products", "feedId", "feedName",
            "waterLitres", "ec", "ph", "ownKindId", "ownKindName", "reservoirLevel", "harvestAmount",
            "harvestUnit", "notes", "outerPotEmptiedAt", "id", "createdAt", "updatedAt", "deletedAt",
        )

        fun read(stored: JsonObject) = careLogFields(stored).let { row -> PlantCareEntry(
            occurredOn = row["occurredOn"].string?.let(LocalDate::parse) ?: MIN_DAY,
            kind = row["kind"].string?.let { name -> CareKind.entries.first { it.name.equals(name, true) } } ?: CareKind.Watered,
            moisture = row["moisture"]?.jsonPrimitive?.intOrNull,
            products = row["products"]?.jsonArray.orEmpty().map { it.jsonObject },
            feedId = guid(row["feedId"].string),
            feedName = row["feedName"].string,
            waterLitres = row.decimal("waterLitres"),
            ec = row.decimal("ec"),
            ph = row.decimal("ph"),
            ownKindId = guid(row["ownKindId"].string),
            ownKindName = row["ownKindName"].string,
            reservoirLevel = row["reservoirLevel"]?.jsonPrimitive?.intOrNull,
            harvestAmount = row.decimal("harvestAmount"),
            harvestUnit = row["harvestUnit"].string?.let { DotNetEnum.parse(it, HarvestUnit.entries) },
            notes = row["notes"].string,
            extra = JsonObject(row.filterKeys { it !in known }),
        ) }
    }
}

/**
 * A care log, its doses too, with the names the app reads. Core takes a field in any letter case and the last one
 * wins, so everything that reads a stored log goes through this.
 */
fun careLogFields(stored: JsonObject): JsonObject {
    val log = objectsInAnyCase(stored.inAnyCase(careLogNames), CareLog.serializer().descriptor)
    val doses = log["products"] as? JsonArray ?: return log
    val read = doses.map { if (it is JsonObject) it.inAnyCase(doseFields) else it }
    if (read.indices.all { read[it] === doses[it] }) return log
    return JsonObject(log + ("products" to JsonArray(read)))
}

private val careLogNames = PlantCareEntry.known - "id"

/** A stored record's fields as they are read: care logs and history lines take any letter case. */
fun RawRecord.dataAsRead(): JsonObject = when (key.kind) {
    RecordKinds.careLogs.name -> careLogFields(data)
    RecordKinds.timeline.name -> timelineFields(data)
    RecordKinds.propagationCareLogs.name -> data.inAnyCase(setOf("updatedAt", "deletedAt"))
    else -> data
}

internal fun cleanCareText(text: String?) = text?.let(DotNetText::trim)?.takeIf { it.isNotEmpty() }

internal fun JsonObject.decimal(field: String) = this[field]?.jsonPrimitive?.contentOrNull

// Core's decimal has a 96 bit coefficient and a scale between zero and 28.
private val decimalFormat = Regex("(0|[1-9][0-9]{0,28})([.][0-9]{1,28})?")
private fun String.nonNegative(): Boolean {
    if (!decimalFormat.matches(this)) return false
    val digits = replace(".", "").trimStart('0')
    return digits.length < 29 || digits.length == 29 && digits <= "79228162514264337593543950335"
}

private fun String.positive() = nonNegative() && any { it in '1'..'9' }

private fun String.inRange(max: Int): Boolean {
    if (!nonNegative()) return false
    val whole = substringBefore('.').toIntOrNull() ?: return false
    return whole < max || whole == max && substringAfter('.', "").all { it == '0' }
}

internal fun String?.number(): JsonElement {
    if (this == null) return JsonNull
    require(nonNegative())
    return Json.parseToJsonElement(this)
}

internal fun validDose(dose: JsonObject): Boolean =
    cleanCareText(dose["name"].string) != null &&
        dose.decimal("amount")?.nonNegative() != false && (dose.decimal("per") ?: "1").positive()

internal val doseFields = setOf("productId", "name", "amount", "unit", "per", "perUnit")

/** A dose keeps its extra fields after the six fields in ProductDose. */
internal fun careDose(dose: JsonObject, currentName: String? = null): JsonObject = buildJsonObject {
    put("productId", JsonPrimitive(dose["productId"].string?.let { requireNotNull(guid(it)) }))
    put("name", currentName ?: dose["name"].string.orEmpty())
    put("amount", dose["amount"] ?: JsonNull)
    put("unit", dose["unit"] ?: JsonPrimitive("Millilitres"))
    put("per", dose["per"] ?: JsonPrimitive(1))
    put("perUnit", dose["perUnit"] ?: JsonPrimitive("Litres"))
    for ((key, value) in dose) if (key !in doseFields) put(key, value)
}
