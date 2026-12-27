package app.stikling.core.propagations

import app.stikling.core.storage.isWebField
import app.stikling.core.measurements.MeasurementAmount
import app.stikling.core.storage.webField
import app.stikling.core.model.*
import app.stikling.core.plantform.ArrivalName
import app.stikling.core.plantform.ArrivalProblemName
import app.stikling.core.plantform.VerdictName
import app.stikling.core.plantform.PlantRecordRules
import app.stikling.core.stock.compareDecimal
import app.stikling.core.stock.storedDecimal
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

internal object PropagationFormRow {
    val names = ("nickname collectionNumber genus species cultivar nameQualifier nameNote parentPlantId seedLotId parentIsGuess " +
        "source sellerId arrivedIn verdict verdictReason verdictRating arrivalProblems arrivalNote type medium soilMixId soilBatchId " +
        "container containerPotId placeId experiment startedOn rootedOn finishedOn firstRootOn firstLeafOn seedsGerminated " +
        "firstGerminatedOn cormSizeMm rootingAids driedForHours waterChangeDays initialCount pottedUpCount failedCount givenAwayCount " +
        "splitOffCount splitFromId stage notes traits sitterNote coverPhotoId hiddenFromPublicPage dormantSince attention attentionLater spareCount").split(' ')
    private val counts = listOf("pottedUpCount", "failedCount", "givenAwayCount", "splitOffCount")
    private val integers = counts + listOf("initialCount", "verdictRating", "seedsGerminated", "driedForHours", "waterChangeDays", "spareCount")
    private val flags = listOf("parentIsGuess", "hiddenFromPublicPage")
    private enum class RootAid { RootingPowder, RootingGel, Cinnamon, WillowWater, HumidityDome, HeatMat }
    val aids = RootAid.entries.map { it.name }
    private val choices = setOf("nameQualifier","arrivedIn","verdict")
    private val stamps = listOf("id", "createdAt", "updatedAt", "deletedAt", "inPlantMedium")

    fun unknown(fields: JsonObject) = fields.filterKeys { k -> (names + stamps).none { it.isWebField(k) } }

    fun read(fields: JsonObject, base: JsonObject?, key: String, today: LocalDate, update: Boolean = false, original: Boolean = false): JsonObject {
        require(fields.keys.none { k -> stamps.any { it.isWebField(k) } })
        val data = names.associateWithTo(linkedMapOf()) { k ->
            val value = fields.webField(k) ?: base?.webField(k) ?: default(k)
            val word = value.string
            val normalized: JsonElement = when {
                k == "arrivalProblems" -> JsonArray((value as? JsonArray).orEmpty().mapNotNull { item ->
                    item.string?.let { DotNetEnum.parse(it,ArrivalProblemName.entries)?.name }?.let(::JsonPrimitive)
                }.distinct())
                value == JsonNull -> { require(default(k) == JsonNull); JsonNull }
                k == "type" -> strict(value, PropagationType.entries)
                k == "stage" -> strict(value, PropagationStage.entries)
                k == "medium" -> strict(value, GrowingMedium.entries)
                k in choices -> (when(k) {
                    "nameQualifier" -> word?.let { DotNetEnum.parse(it,NameQualifier.entries)?.name }
                    "arrivedIn" -> word?.let { DotNetEnum.parse(it,ArrivalName.entries)?.name }
                    else -> word?.let { DotNetEnum.parse(it,VerdictName.entries)?.name }
                })?.let(::JsonPrimitive) ?: JsonNull
                k in integers -> JsonPrimitive(requireNotNull((value as? JsonPrimitive)?.content?.toIntOrNull()))
                k in flags -> { require(value is JsonPrimitive && !value.isString); JsonPrimitive(requireNotNull(value.booleanOrNull)) }
                k == "cormSizeMm" -> {
                    val amount = requireNotNull(storedDecimal(value))
                    // Preserve .NET's decimal scale in the wire record. An oversized coefficient is first rounded by its reader.
                    runCatching { MeasurementAmount.readStored(value as JsonPrimitive).json }.getOrElse { Json.parseToJsonElement(amount) }
                }
                k.endsWith("Id") -> JsonPrimitive(requireNotNull(guid(word)))
                k.endsWith("On") || k == "dormantSince" -> {
                    require(word != null && word.length == 10 && LocalDate.parse(word).year in 1..9999)
                    JsonPrimitive(word)
                }
                k == "rootingAids" -> JsonArray((value as? JsonArray ?: throw IllegalArgumentException(k)).map { strict(it,RootAid.entries) })
                k == "traits" -> { require(value is JsonArray && value.all { it.string != null }); value }
                k == "attention" || k == "attentionLater" -> {
                    require(value is JsonObject)
                    val keys = if (k == "attention") listOf("reason", "since") else listOf("flagSince", "from")
                    val member = buildJsonObject {
                        for (name in keys) value.webField(name)?.let { put(name,it) }
                        for ((name,item) in value) if (keys.none { it.isWebField(name) }) put(name,item)
                    }
                    require(PlantRecordRules.fits(k,member))
                    member
                }
                else -> JsonPrimitive(requireNotNull(word))
            }
            normalized
        }
        if (original) return JsonObject(data)
        // PropagationForm.SaveAsync clears these first, so a hidden field neither refuses the form nor moves the stage.
        if (data["type"].string != "Seed") {
            data["seedsGerminated"] = JsonNull
            data["firstGerminatedOn"] = JsonNull
        }
        if (data["type"].string != "Corm") data["cormSizeMm"] = JsonNull
        data["collectionNumber"] = JsonPrimitive(PlantRecordRules.collectionNumber(data["collectionNumber"].string))
        // What came from a plant here has no seller of its own.
        if (data["parentPlantId"] != JsonNull) {
            data["source"] = JsonNull
            data["sellerId"] = JsonNull
        }
        if (data["medium"].string != "Soil") {
            data["soilMixId"] = JsonNull
            data["soilBatchId"] = JsonNull
        }
        if (data["parentPlantId"] == JsonNull) data["parentIsGuess"] = JsonPrimitive(false)
        fun n(k: String) = data[k]?.jsonPrimitive?.intOrNull
        val initial = n("initialCount")!!
        require(initial >= 1 && counts.all { n(it)!! >= 0 } && counts.sumOf { n(it)!!.toLong() } <= initial.toLong())
        if (update) {
            val remaining = initial - counts.sumOf { n(it)!! }
            if (remaining <= 0) {
                data["stage"] = JsonPrimitive(if (n("pottedUpCount")!! + n("givenAwayCount")!! > 0) "Done" else "Failed")
                if (data["finishedOn"] == JsonNull) data["finishedOn"] = JsonPrimitive(today.toString())
                for (field in listOf("dormantSince", "attention", "attentionLater")) data[field] = JsonNull
            } else if (data["stage"].string in listOf("Done", "Failed")) {
                data["stage"] = JsonPrimitive(if (data["rootedOn"] != JsonNull) "Rooted" else if (data["firstRootOn"] != JsonNull || data["firstGerminatedOn"] != JsonNull) "Rooting" else "Started")
                data["finishedOn"] = JsonNull
            }
            if (data["firstRootOn"] != JsonNull && data["stage"].string == "Started") data["stage"] = JsonPrimitive("Rooting")
            if (data["stage"].string == "Rooted" && data["rootedOn"] == JsonNull) data["rootedOn"] = JsonPrimitive(today.toString())
        }
        storedDecimal(data["cormSizeMm"])?.let { require(it != "0" && !it.startsWith('-') && compareDecimal(it, "200") <= 0) }
        val model = Propagation(id = key, startedOn = LocalDate.parse(data.getValue("startedOn").jsonPrimitive.content),
            initialCount = initial, waterChangeDays = n("waterChangeDays"), // An unknown medium is neither water nor a corm riser; keep its actual number in the row.
            medium = data["medium"].string?.let(GrowingMedium::valueOf) ?: GrowingMedium.Other,
            dormantSince = data["dormantSince"].string?.let(LocalDate::parse))
        // The exact decimal guard above replaces the older floating-point size check.
        validateBatch(JsonObject(data - "cormSizeMm"), model, false, today)
        return JsonObject(data)
    }

    /**
     * The changed arrival problems with the stored ones this version doesn't know, which [read] leaves out. Empty when
     * they weren't changed.
     */
    fun arrivalKept(fields: JsonObject, base: JsonObject, before: JsonObject, after: JsonObject): Map<String, JsonElement> {
        val key = "arrivalProblems"
        val known = after.getValue(key).jsonArray
        if (known == before[key]) return emptyMap()
        val stored = (base.webField(key) as? JsonArray).orEmpty()
        val kept = (fields.webField(key) as? JsonArray).orEmpty().filter { item ->
            item in stored && item.string?.let { DotNetEnum.parse(it,ArrivalProblemName.entries) } == null
        }
        return mapOf(key to JsonArray(known + kept))
    }

    fun equal(k: String, a: JsonElement?, b: JsonElement?): Boolean =
        if (k == "cormSizeMm") storedDecimal(a) == storedDecimal(b) else a == b

    /** System.Text.Json writes known numbers as names and keeps undefined Int32 enum values as numbers. */
    private fun <T: Enum<T>> strict(value: JsonElement, options: List<T>): JsonPrimitive {
        val p = value as? JsonPrimitive ?: throw IllegalArgumentException("Expected an enum.")
        val n = if (p.isString) DotNetText.trim(p.content).toIntOrNull() else p.intOrNull
        if (n != null) return options.getOrNull(n)?.name?.let(::JsonPrimitive) ?: JsonPrimitive(n)
        require(p.isString)
        return JsonPrimitive(requireNotNull(DotNetEnum.parse(p.content,options,ignoreCase=true)).name)
    }

    private fun default(k: String): JsonElement = when (k) {
        in flags -> JsonPrimitive(false)
        in counts -> JsonPrimitive(0)
        "initialCount" -> JsonPrimitive(1)
        "type" -> JsonPrimitive("Cutting")
        "medium" -> JsonPrimitive("Water")
        "stage" -> JsonPrimitive("Started")
        "startedOn" -> JsonPrimitive("0001-01-01")
        "arrivalProblems", "rootingAids", "traits" -> JsonArray(emptyList())
        else -> JsonNull
    }
}
