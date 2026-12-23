package app.stikling.core.propagations

import app.stikling.core.measurements.webField
import app.stikling.core.model.*
import app.stikling.core.plantform.PlantRecordRules
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

/** The web's strict enum reader accepts numbers and case-insensitive names. Never confuse a present number with a missing field. */
internal fun JsonObject.batchChoice(name: String): JsonElement? {
    val raw = webField(name) ?: return null
    val known = when (name) {
        "type" -> BatchFormRules.types
        "medium" -> BatchFormRules.media
        "stage" -> PropagationStage.entries.map { it.name }
        "rootingAids" -> PropagationFormRow.aids
        else -> return raw
    }
    if (name == "rootingAids") {
        if (raw is JsonArray && raw.all { it.string in known }) return raw
    } else if (raw.string in known) return raw
    // Reuse the write package's strict conversion without validating an unrelated field or preparing a write.
    return PropagationFormRow.read(JsonObject(mapOf(name to raw)),null,EMPTY_ID,MIN_DAY,original=true).getValue(name)
}

internal fun JsonObject.batchText(name: String): String? = when (name) {
    "type","medium","stage" -> (batchChoice(name) as? JsonPrimitive)?.content
    else -> webField(name).string
}
internal fun JsonObject.batchId(name: String) = guid(batchText(name))
internal fun JsonObject.batchCount(name: String) = webField(name)?.takeUnless { it == JsonNull }?.let {
    requireNotNull((it as? JsonPrimitive)?.intOrNull) { "Invalid count: $name" }
}
internal fun JsonObject.batchPresent(name: String) = webField(name)?.let { it != JsonNull } ?: false
internal fun JsonObject.batchList(name: String): List<String> = batchChoice(name)?.let {
    require(it is JsonArray)
    it.map { item -> if (name == "rootingAids") item.jsonPrimitive.content else requireNotNull(item.string) }
}.orEmpty()

data class BatchFormSections(
    val numberOnTop: Boolean, val sellerOpen: Boolean, val arrivalOpen: Boolean, val locationOpen: Boolean,
    val setupOpen: Boolean, val progressOpen: Boolean, val sitterOpen: Boolean, val swapOpen: Boolean,
    val traitsOpen: Boolean, val focus: String?,
)

data class BatchFormVisibility(
    val ownRoots: Boolean, val readyBy: Boolean, val mix: Boolean, val parentGuess: Boolean,
    val seller: Boolean, val arrival: Boolean, val photos: Boolean, val aboutInMain: Boolean,
    val waterChange: Boolean, val corm: Boolean, val counts: Boolean, val givenAway: Boolean,
    val stages: List<String>, val stageEnabled: Boolean, val rootedOn: Boolean, val seeds: Boolean,
    val firstRootAndLeaf: Boolean,
)

object BatchFormRules {
    val types = PropagationType.entries.map { it.name }
    val media = GrowingMedium.entries.map { it.name }
    val rootingAids = PropagationFormRow.aids
    val manualStages = listOf("Started", "Rooting", "Rooted")
    fun canEdit(role: CollectionRole) = role == CollectionRole.Editor

    fun initialSections(form: JsonObject, new: Boolean, anyNumber: Boolean, sellerText: String?, location: String?, field: String?): BatchFormSections {
        fun words(key: String) = !form.batchText(key).isNullOrBlank()
        val focus = when {
            field == "water-change-days" -> field
            !new && field in listOf("first-root","first-leaf") -> field
            else -> null
        }
        return BatchFormSections(
            anyNumber || words("collectionNumber"),
            !sellerText.isNullOrBlank() || (!new && (form.batchPresent("sellerId") || words("source"))),
            !new && (form.batchPresent("arrivedIn") || form.batchList("arrivalProblems").isNotEmpty() || words("arrivalNote")),
            !new && !location.isNullOrBlank(),
            focus == "water-change-days" || !new && (words("container") || form.batchList("rootingAids").isNotEmpty() ||
                listOf("driedForHours", "waterChangeDays", "cormSizeMm").any(form::batchPresent) || words("experiment")),
            focus in listOf("first-root","first-leaf") || !new && (form.batchText("stage")?.let { it != "Started" } == true ||
                listOf("rootedOn","firstRootOn","firstLeafOn","seedsGerminated","firstGerminatedOn").any(form::batchPresent)),
            !new && words("sitterNote"), !new && (form.batchCount("spareCount") ?: 0) > 0,
            !new && form.batchList("traits").isNotEmpty(), focus,
        )
    }

    fun visibility(form: JsonObject, original: JsonObject?, sellerText: String?): BatchFormVisibility {
        val new = original == null
        val type = form.batchText("type") ?: "Cutting"
        val medium = form.batchText("medium") ?: "Water"
        val stage = form.batchText("stage") ?: "Started"
        val active = stage !in listOf("Done","Failed")
        val parent = form.batchPresent("parentPlantId")
        val counts = listOf("pottedUpCount","failedCount","givenAwayCount").any { (original?.batchCount(it) ?: 0) > 0 }
        return BatchFormVisibility(new && type in listOf("Offset","Division"), new, medium == "Soil",
            parent, !parent, !parent && !sellerText.isNullOrBlank(), new, !new,
            medium in listOf("Water","CormRiser"), type == "Corm", counts, (original?.batchCount("givenAwayCount") ?: 0) > 0,
            if (active) manualStages else manualStages + stage, active, stage == "Rooted" || form.batchPresent("rootedOn"),
            type == "Seed", !new)
    }

    fun minCount(form: JsonObject) = maxOf(1, listOf("pottedUpCount","failedCount","givenAwayCount","splitOffCount").sumOf { form.batchCount(it) ?: 0 })

    /** Only an automatic date continues following the oldest photograph. */
    fun photoDate(today: LocalDate, current: LocalDate, previousGuess: LocalDate?, keepToday: Boolean, photoDays: List<LocalDate>): LocalDate {
        if (keepToday || current != today && current != previousGuess) return current
        return minOf(today, photoDays.minOrNull() ?: today)
    }

    fun drying(hours: Int) = if (hours >= 24 && hours % 24 == 0) hours / 24 to true else hours to false
    fun dryingHours(amount: Int?, days: Boolean): Int? = amount?.takeIf { it in 1..999 }?.let { if (days) it * 24 else it }

    /** The editable number suggested from the parent skips numbers used anywhere in the collection. */
    fun nextNumber(parent: String?, used: List<String?>): String? {
        val code = PlantRecordRules.collectionNumber(parent) ?: return null
        val prefix = if (code.any { it in 'a'..'z' }) "$code-" else code
        val taken = used.mapNotNull(PlantRecordRules::collectionNumber).toSet()
        var i = 1
        while (true) {
            var n = i++
            var part = ""
            while (n > 0) { n--; part = ('a' + n % 26) + part; n /= 26 }
            if (prefix + part !in taken) return prefix + part
        }
    }

    fun cleanup(fields: JsonObject, dryFirst: Boolean, dryAmount: Int?, dryInDays: Boolean, plantsFromIt: Int, editing: Boolean): JsonObject {
        require(!dryFirst || dryAmount != null && dryAmount in 1..999) { "DryMessage" }
        require(!editing || (fields.batchCount("pottedUpCount") ?: 0) >= plantsFromIt) { "PottedUpBelowPlants" }
        return JsonObject(fields + buildMap {
            put("collectionNumber", JsonPrimitive(PlantRecordRules.collectionNumber(fields.batchText("collectionNumber"))))
            put("driedForHours", JsonPrimitive(if (dryFirst) dryingHours(dryAmount,dryInDays) else null))
            if (fields.batchText("type") != "Seed") { put("seedsGerminated", JsonNull); put("firstGerminatedOn", JsonNull) }
            if (fields.batchText("type") != "Corm") put("cormSizeMm", JsonNull)
            if (fields.batchText("medium") != "Soil") { put("soilMixId", JsonNull); put("soilBatchId", JsonNull) }
            if (fields.batchPresent("parentPlantId")) { put("sellerId", JsonNull); put("source", JsonNull) }
        })
    }

    fun back(editId: String?, lotId: String?, parentId: String?): String = when {
        editId != null -> "propagations/$editId"
        lotId != null -> "seedlots/$lotId"
        parentId != null -> "plants/$parentId"
        else -> "propagations"
    }
}
