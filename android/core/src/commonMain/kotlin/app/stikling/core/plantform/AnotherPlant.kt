package app.stikling.core.plantform

import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Same allowlist as Plant.Duplicate(). Copy neither the raw source record nor any identity, history or photo. */
private val duplicateFields = setOf(
    "genus", "species", "cultivar", "nameQualifier", "nameNote", "placeId", "light", "likesLight", "likesWater",
    "likesHumidity", "growingSeason", "restHow", "eatsIt", "lowestTemperature", "goodMonths", "origin", "raisedAs",
    "source", "sellerId", "pricePaid", "medium", "soilMixId", "soilBatchId", "wateringFeedId", "wateringFeedEvery",
    "waterBy", "waterType", "tags", "needsAHand", "traits", "ownFields", "parentPlantId", "parentIsGuess",
)

internal fun PlantFormDraft.anotherPlant(newId: String, today: LocalDate): PlantFormDraft {
    val defaults = PlantRow.defaults.filterKeys { it in PlantRecordRules.changeable }
    // These optional enums have TolerantNullableEnumConverter on Plant.cs. A new copy
    // gets the canonical known value or null, unlike an edit that preserves the raw source.
    val row = PlantRow(values)
    val tolerantChoices = mapOf(
        "nameQualifier" to JsonPrimitive(row.tolerant("nameQualifier", SurenessName.entries)?.name),
        "raisedAs" to JsonPrimitive(row.tolerant("raisedAs", RaisedName.entries)?.name),
        "waterType" to JsonPrimitive(row.tolerant("waterType", WaterTypeName.entries)?.name),
    )
    val fields = JsonObject(defaults + values.filterKeys { it in duplicateFields } + tolerantChoices +
        ("acquiredOn" to JsonPrimitive(today.toString())))
    return PlantFormDraft(newId, true, fields, fields, seller, seller, copyOf = id, copyDate = choice("acquiredOn"))
}
