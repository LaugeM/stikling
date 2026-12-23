package app.stikling.core.orders

import app.stikling.core.measurements.webField
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.model.RecordReader
import app.stikling.core.plantform.PlantRecordRules
import app.stikling.core.sellers.sellerValidationView
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.core.sync.wireJson
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

/** A retry links an entity only if its web fields can be read; it does not revalidate the form or save the target. */
internal fun readUnpackTarget(row: RawRecord, plant: Boolean, ctx: WriteContext) {
    val raw = row.data
    val known = (if (plant) PlantRecordRules.changeable else cuttingKeys) + listOf("id", "createdAt", "updatedAt", "deletedAt")
    val fields = buildJsonObject {
        for (key in known) {
            val value = raw.webField(key) ?: continue
            if (value == JsonNull) {
                require(key !in requiredScalars) { "Null is not readable for $key." }
                // Nullable collection references in a web record need not be materialized for this read-only link.
                continue
            }
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            val normalized = when {
                key in decimals -> wireJson.parseToJsonElement(requireNotNull(storedDecimal(value)))
                key in integers -> JsonPrimitive(requireNotNull((value as? JsonPrimitive)?.content?.toIntOrNull()) { "Unreadable count: $key." })
                key == "id" || key.endsWith("Id") -> JsonPrimitive(requireNotNull(guid(text)) { "Unreadable ID: $key." })
                key in booleans -> {
                    require(value is JsonPrimitive && !value.isString && value.booleanOrNull != null)
                    value
                }
                key in strings -> { require(text != null); value }
                key.endsWith("At") -> {
                    requireNotNull(timestamp(text, ctx.zone)) { "Unreadable instant: $key." }
                    value
                }
                key in days -> {
                    require(text != null && text.length == 10 && LocalDate.parse(text).year in 1..9999)
                    value
                }
                key in stringLists -> JsonArray(value.jsonArray.filter { it != JsonNull }.onEach {
                    require(it is JsonPrimitive && it.isString)
                })
                else -> value
            }
            put(key, normalized)
        }
    }
    // Existing enum conversion accepts numeric, case-varied and forward enum values, just like the web model.
    val snapshot = sellerValidationView(fields, plant)
    val reader = RecordReader(ctx.zone)
    if (plant) requireNotNull(reader.decode<Plant>(snapshot)) else requireNotNull(reader.decode<Propagation>(snapshot))
}

private val decimals = setOf("pricePaid", "soldPrice", "reservoirFillCm", "lowestTemperature", "cormSizeMm")
private val integers = setOf("verdictRating", "count", "waterAt", "wateringFeedEvery", "dryWeightGrams", "wateredWeightGrams",
    "quarantineDays", "transitionCheckWeeks", "initialCount", "pottedUpCount", "failedCount", "givenAwayCount", "splitOffCount",
    "seedsGerminated", "driedForHours", "waterChangeDays", "spareCount")
private val booleans = setOf("eatsIt", "parentIsGuess", "livesElsewhere", "waterInOuterPot", "wateringReminder", "favourite", "hiddenFromPublicPage")
private val requiredScalars = booleans + setOf("id", "createdAt", "updatedAt", "origin", "status", "medium", "potsTaken",
    "type", "stage", "startedOn", "initialCount", "pottedUpCount", "failedCount", "givenAwayCount", "splitOffCount")
private val strings = setOf("nickname", "collectionNumber", "genus", "species", "cultivar", "nameNote", "source", "verdictReason",
    "arrivalNote", "livesWith", "causeOfDeath", "getAgainWhy", "leftTo", "leftFor", "notes", "sitterNote", "container", "experiment")
private val days = setOf("pottedWithSince", "statusSince", "wateringSince", "weighedOn", "quarantinedSince", "dormantSince",
    "transitionSince", "rootsWashedOn", "firstWaterRootOn", "firstNewLeafOn", "startedOn", "rootedOn", "finishedOn",
    "firstRootOn", "firstLeafOn", "firstGerminatedOn")
private val stringLists = setOf("tags", "needsAHand", "traits")
