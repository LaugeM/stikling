package app.stikling.core.propagations

import app.stikling.core.model.*
import app.stikling.core.plantform.formText
import app.stikling.core.sync.hasValue
import app.stikling.core.sync.string
import app.stikling.core.today.displayName
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

private val codePattern = Regex("[0-9]{1,6}(?:[a-z]+[0-9]*)?(?:-[a-z]+[0-9]*)*")

internal fun collectionNumber(data: JsonObject): String? =
    formText(data["collectionNumber"].string)?.let { formText(DotNetText.lower(it).removePrefix("#")) }

internal fun goodMonths(months: JsonObject?): JsonElement {
    if (months == null) return JsonNull
    val known = buildJsonObject {
        for (kind in listOf("Cuttings", "Repotting", "Pruning", "Dividing")) {
            val picked = (months[kind] as? JsonArray).orEmpty().map { it.jsonPrimitive.int }
                .filter { it in 1..12 }.distinct().sorted()
            if (picked.isNotEmpty()) put(kind, JsonArray(picked.map(::JsonPrimitive)))
        }
    }
    return if (known.isEmpty()) JsonNull else known
}

internal fun displayName(data: JsonObject): String {
    fun clean(key: String) = formText(data[key].string)
    val plant = Plant(
        id = data.id("id")!!, nickname = clean("nickname"), genus = clean("genus"),
        species = clean("species"), cultivar = clean("cultivar"), nameNote = clean("nameNote"),
        nameQualifier = data["nameQualifier"].string?.let { DotNetEnum.parse(it, NameQualifier.entries) },
    )
    return plant.displayName("en")
}

private fun validateName(data: JsonObject) {
    val qualifier = data.text("nameQualifier")
    val genus = formText(data["genus"].string)
    require(formText(data["nickname"].string) != null || genus != null || qualifier == "Unknown")
    require(qualifier !in listOf("Cf", "Aff") || formText(data["species"].string) != null)
    require(qualifier != "Sp" || genus != null)
    collectionNumber(data)?.let { require(it.length <= 24 && codePattern.matches(it)) }
}

private fun JsonObject.number(field: String) = this[field]?.jsonPrimitive?.doubleOrNull

internal fun validateBatch(data: JsonObject, batch: Propagation, done: Boolean, today: LocalDate) {
    validateName(data)
    data.day("rootedOn")?.let { require(it >= batch.startedOn) }
    for (field in listOf("firstRootOn", "firstLeafOn", "firstGerminatedOn"))
        data.day(field)?.let { require(it in batch.startedOn..today) }
    data.int("seedsGerminated")?.let { require(it in 0..batch.initialCount) }
    data.number("cormSizeMm")?.let { require(it > 0 && it <= 200) }
    if (!done) batch.dormantSince?.let { require(it <= today) }
    data.int("spareCount")?.let { require(it >= 0) }
    if (batch.medium == GrowingMedium.Water || batch.medium == GrowingMedium.CormRiser)
        batch.waterChangeDays?.let { require(it in 1..60) }
}

// Plant.Validate also runs on the target and on any companions moved to it.
internal fun validatePlant(data: JsonObject, today: LocalDate) {
    validateName(data)
    val id = data.id("id")
    require(id != data.id("parentPlantId") && id != data.id("pottedWithPlantId"))
    data.id("innerPotId")?.let { require(it != data.id("outerPotId")) }
    data.number("reservoirFillCm")?.let { require(it > 0) }
    for (field in listOf("pricePaid", "soldPrice")) data.number(field)?.let { require(it >= 0) }
    data["acquiredOn"].string?.let { require(LooseDate(it).start <= today) }
    for (field in listOf("quarantinedSince", "dormantSince", "transitionSince"))
        data.day(field)?.let { require(it <= today) }
    val start = data.day("transitionSince") ?: MIN_DAY
    for (field in listOf("rootsWashedOn", "firstWaterRootOn", "firstNewLeafOn"))
        data.day(field)?.let { require(it in start..today) }
    for (field in listOf("count", "quarantineDays")) data.int(field)?.let { require(it >= 1) }
    data.int("transitionCheckWeeks")?.let { require(it in 1..52) }
    data.int("waterAt")?.let { require(it in 1..10) }
    val dry = data.number("dryWeightGrams")
    val wet = data.number("wateredWeightGrams")
    require(listOfNotNull(dry, wet).all { it > 0 && it <= 100000 })
    if (dry != null && wet != null) require(dry < wet)
    if (data.hasValue("potsTaken") && data.text("potsTaken") != "None")
        require(data.text("status") in listOf("GivenAway", "Sold"))
    data.number("lowestTemperature")?.let { require(it in -60.0..40.0) }
}
