package app.stikling.core.propagations

import app.stikling.core.measurements.webField
import app.stikling.core.model.DotNetText
import app.stikling.core.plantform.PlantRecordRules
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.core.today.Places
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

data class BatchParentChange(val fields: JsonObject, val location: String?)

/** Interactive choices transform only form data and never touch the stored copy. */
object BatchFormChoices {
    private val names = listOf("nickname","genus","species","cultivar","nameQualifier","nameNote")
    private val setup = listOf("type","medium","container","containerPotId","rootingAids","driedForHours","waterChangeDays")

    private fun fromParent(parent: JsonObject, key: String) = if (key == "nickname" && !parent.batchText("genus").isNullOrBlank()) JsonNull
        else parent.webField(key) ?: JsonNull

    fun nameCollapsed(fields: JsonObject, parent: JsonObject?, expanded: Boolean): Boolean = !expanded && parent != null &&
        fields.batchId("parentPlantId") != null && names.take(4).all { key ->
            fields.batchText(key).orEmpty().trim() == fromParent(parent,key).jsonPrimitive.contentOrNull.orEmpty().trim()
        }

    fun parentChanged(fields: JsonObject, parent: RawRecord?, new: Boolean, previousSuggestion: String?, used: List<String?>,
                      location: String?, places: Places): BatchParentChange {
        val nextPlace = if (parent != null && PlantRecordRules.blank(location)) places.nameOf(parent.data.batchId("placeId")) else location
        return BatchParentChange(JsonObject(fields + buildMap {
            put("parentPlantId",JsonPrimitive(parent?.key?.id))
            if (new && (fields.batchText("collectionNumber").isNullOrBlank() || fields.batchText("collectionNumber") == previousSuggestion))
                put("collectionNumber",JsonPrimitive(BatchFormRules.nextNumber(parent?.data?.batchText("collectionNumber"),used)))
            if (parent != null && fields.batchText("genus").isNullOrBlank() && fields.batchText("nickname").isNullOrBlank())
                for (key in names) put(key,fromParent(parent.data,key))
        }),nextPlace)
    }

    fun clashes(code: String?, self: String?, plants: List<RawRecord>, batches: List<RawRecord>): List<RawRecord> {
        val wanted = PlantRecordRules.collectionNumber(code) ?: return emptyList()
        return (plants.filterNot { self != null && it.data.batchId("fromPropagationId") == guid(self) } + batches).filter {
            it.key.id != guid(self) && !it.data.batchPresent("deletedAt") && PlantRecordRules.collectionNumber(it.data.batchText("collectionNumber")) == wanted
        }
    }

    /** The newest from this parent wins over a newer batch of the same genus. */
    fun lastTime(fields: JsonObject, rows: List<RawRecord>, zone: TimeZone): RawRecord? {
        val live = rows.filterNot { it.data.batchPresent("deletedAt") }
        val parent = fields.batchId("parentPlantId")
        val matchingParent = if (parent == null) emptyList() else live.filter { it.data.batchId("parentPlantId") == parent }
        val genus = fields.batchText("genus")?.trim()?.ifEmpty { null }
        val options = matchingParent.ifEmpty { if (genus == null) emptyList() else live.filter { it.data.batchText("genus")?.trim().equals(genus,true) } }
        val match = options.maxWithOrNull(compareBy({ it.data.batchText("startedOn").orEmpty() },{ timestamp(it.data.batchText("createdAt"),zone) })) ?: return null
        return match.takeUnless { sameSetup(fields,it.data) }
    }

    private fun sameSetup(a: JsonObject, b: JsonObject): Boolean {
        fun medium(row: JsonObject) = row.batchText("medium") ?: "Water"
        return (a.batchText("type") ?: "Cutting") == (b.batchText("type") ?: "Cutting") && medium(a) == medium(b) &&
            a.batchText("container").orEmpty().trim() == b.batchText("container").orEmpty().trim() &&
            a.batchList("rootingAids").sorted() == b.batchList("rootingAids").sorted() &&
            a.batchCount("driedForHours") == b.batchCount("driedForHours") &&
            (medium(a) !in listOf("Water","CormRiser") || a.batchCount("waterChangeDays") == b.batchCount("waterChangeDays"))
    }

    fun useLastTime(fields: JsonObject, previous: JsonObject): JsonObject = JsonObject(fields + buildMap {
        for (key in setup) put(key,previous.batchChoice(key) ?: when(key) {
            "type" -> JsonPrimitive("Cutting"); "medium" -> JsonPrimitive("Water")
            "rootingAids" -> JsonArray(emptyList()); else -> JsonNull
        })
        if (previous.batchText("medium") != "Soil") { put("soilMixId",JsonNull); put("soilBatchId",JsonNull) }
    })

    /** Supply the current name from the local names dictionary when one is available. */
    fun wishHere(fields: JsonObject, chosen: RawRecord?, wishes: List<RawRecord>, zone: TimeZone,
                 currentName: (String?,String?) -> Pair<String?,String?> = { g,s -> g to s }): RawRecord? {
        fun clean(value: String?) = value?.trim()?.ifBlank { null }?.let(DotNetText::lower)
        fun parts(row: JsonObject, wish: Boolean): Triple<String?,String?,String?> {
            val species = row.batchText("species").takeUnless { wish && row.batchText("nameQualifier") in listOf("Sp","Unknown") }
            val (g,s) = currentName(row.batchText("genus"),species)
            return Triple(clean(g),clean(s),clean(row.batchText("cultivar")?.trim()?.trim('\'','"')))
        }
        fun open(row: RawRecord) = !row.data.batchPresent("gotOn") && !row.data.batchPresent("deletedAt")
        chosen?.takeIf(::open)?.let { return it }
        val target = parts(fields,false)
        return wishes.filter(::open).filter {
            val wanted = parts(it.data,true)
            if (wanted.first != null) wanted == target else clean(it.data.batchText("name"))?.let { name -> name == clean(fields.batchText("nickname")) } == true
        }.minByOrNull { timestamp(it.data.batchText("createdAt"),zone) ?: app.stikling.core.model.MIN_INSTANT }
    }
}
