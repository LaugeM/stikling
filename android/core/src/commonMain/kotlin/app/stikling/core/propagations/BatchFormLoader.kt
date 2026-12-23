package app.stikling.core.propagations

import app.stikling.core.pots.containerId
import app.stikling.core.measurements.webField
import app.stikling.core.model.*
import app.stikling.core.plantform.PlantRecordRules
import app.stikling.core.rooms.Room
import app.stikling.core.stock.compareDecimal
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.*
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

data class BatchFormRequest(val id: String? = null, val parentId: String? = null, val lotId: String? = null, val wishId: String? = null, val field: String? = null)

data class BatchParent(val id: String, val name: String, val elsewhere: Boolean, val livesWith: String?)

data class BatchFormData(
    val fields: JsonObject, val original: RawRecord?, val parents: List<BatchParent>, val rooms: List<Room>,
    val location: String?, val sellerText: String?, val containerText: String?, val plantsFromIt: Int,
    val sellers: List<String>, val containers: List<RawRecord>, val mixes: List<RawRecord>,
    val soilBatches: List<RawRecord>, val mixings: List<RawRecord>, val experiments: List<String>,
    val traits: List<String>, val wish: RawRecord?, val wishes: List<RawRecord>, val plants: List<RawRecord>,
    val propagations: List<RawRecord>, val sections: BatchFormSections,
    val knownSeller: Boolean, val knownContainer: Boolean, val inches: Boolean, val places: Places,
)

/** Reads the records for one visit. A form does not reload during edits. */
class BatchFormLoader internal constructor(private val read: suspend (String) -> List<RawRecord>, private val zone: TimeZone,
    private val personalSettings: suspend () -> List<RawRecord> = { emptyList() }) {
    constructor(store: RecordStore, space: RecordSpace, person: RecordSpace, zone: TimeZone): this(
        { kind -> store.list(space,kind) },zone,{ store.list(person,"settings") })
    suspend fun load(request: BatchFormRequest, role: CollectionRole, today: LocalDate, language: String): BatchFormData? {
        require(BatchFormRules.canEdit(role)) { "Editing a propagation requires edit access." }
        suspend fun rows(kind: String) = read(kind)
        suspend fun live(kind: String) = rows(kind).filterNot { it.data.batchPresent("deletedAt") }
        val reader = RecordReader(zone)
        val new = request.id == null
        val plantRows = live("plants")
        val batches = live("propagations")
        val old = request.id?.let { target -> batches.firstOrNull { it.key.id == guid(target) } ?: return null }
        val plants = plantRows.map { requireNotNull(reader.decode<Plant>(it.data)) }
        val wishes = if (new) live("wishes").filterNot { it.data.batchPresent("gotOn") } else emptyList()
        val wish = wishes.firstOrNull { it.key.id == guid(request.wishId) }
        val lot = if (new && request.lotId != null) live("seedLots").firstOrNull { it.key.id == guid(request.lotId) } else null
        val cross = lot?.data?.batchId("crossId")?.let { id -> live("crosses").firstOrNull { it.key.id == id } }
        val parent = plantRows.firstOrNull { it.key.id == (if (lot == null) guid(request.parentId) else cross?.data?.batchId("podParentPlantId")) }
        val numbers = (plantRows + batches).map { it.data.batchText("collectionNumber") }
        val start = if (old != null) PropagationFormRow.read(JsonObject(emptyMap()),old.data,old.key.id,today,original=true)
            else buildJsonObject {
                put("type", if (lot != null) "Seed" else "Cutting")
                put("medium", if (lot != null) "Soil" else "Water")
                put("initialCount", if (lot != null) seedCount(lot.data) else 1)
                put("stage","Started"); put("startedOn",today.toString())
                val source = (lot ?: parent ?: wish)?.data
                if (source != null) {
                    for (key in listOf("genus","species","cultivar")) put(key,source.webField(key) ?: JsonNull)
                    if (lot != null) {
                        put("seedLotId",lot.key.id)
                        put("source",source.webField("source") ?: JsonNull); put("sellerId",source.webField("sellerId") ?: JsonNull)
                        if (!source.batchPresent("genus")) put("genus",JsonPrimitive(parent?.data?.batchText("genus")))
                        if (!source.batchPresent("species")) put("species",JsonPrimitive(parent?.data?.batchText("species")?.takeUnless {
                            parent.data.batchText("nameQualifier") in listOf("Sp","Unknown")
                        }))
                    } else {
                        for (key in listOf("nameQualifier","nameNote")) put(key,source.webField(key) ?: JsonNull)
                        if (source.batchText("genus").isNullOrBlank()) put("nickname",source.webField(if (parent != null) "nickname" else "name") ?: JsonNull)
                        if (parent != null) put("placeId",source.webField("placeId") ?: JsonNull)
                        else put("source",source.webField("foundAt") ?: JsonNull)
                    }
                    if (parent != null) {
                        put("parentPlantId",parent.key.id)
                        put("collectionNumber",JsonPrimitive(BatchFormRules.nextNumber(parent.data.batchText("collectionNumber"),numbers)))
                    }
                }
            }
        val standing = batches.map { Propagation(it.key.id, placeId=it.data.batchId("placeId")) }
        val places = Places(rows("places").mapNotNull { reader.decode<Place>(it.data,keepMerges=true) })
        val location = places.nameOf(start.batchId("placeId"))
        val allSellers = rows("sellers")
        val sellerMap = allSellers.associateBy { it.key.id }
        fun time(row: RawRecord, key: String) = timestamp(row.data.batchText(key),zone) ?: MIN_INSTANT
        val sellerLinks = MergeTargets(allSellers.map { MergeLink(it.key.id,time(it,"createdAt"),it.data.batchPresent("deletedAt"),it.data.batchId("mergedIntoId")) })
        val liveSellers = allSellers.filterNot { it.data.batchPresent("deletedAt") }.sortedWith(compareBy({time(it,"createdAt")},{it.key.id}))
        fun clean(value: String?) = value?.let {
            buildString {
                var spacePending = false
                for (ch in it) if (DotNetText.isWhiteSpace(ch)) spacePending = isNotEmpty() else {
                    if (spacePending) append(' ')
                    append(ch)
                    spacePending = false
                }
            }.ifEmpty { null }
        }
        fun sameName(text: String?, cleaned: String) = clean(text)?.let(DotNetText::ignoreCaseKey) == DotNetText.ignoreCaseKey(cleaned)
        fun seller(row: JsonObject): RawRecord? {
            val id = row.batchId("sellerId")
            if (id != null) return sellerMap[sellerLinks.find(id)]
            val name = clean(row.batchText("source")) ?: return null
            return liveSellers.firstOrNull { sameName(it.data.batchText("name"),name) } ?: sellerMap[sellerLinks.find(sellerId(name))]
        }
        val sellerText = seller(start)?.data?.batchText("name") ?: start.batchText("source")
        val uses = (plantRows+batches).mapNotNull { seller(it.data)?.key?.id }.groupingBy { it }.eachCount()
        val pots = live("pots").filter { (it.data.webField("forPropagation") as? JsonPrimitive)?.booleanOrNull == true }
            .sortedWith(compareBy({time(it,"createdAt")},{it.key.id}))
        fun pot(row: JsonObject): RawRecord? {
            val id = row.batchId("containerPotId")
            if (id != null) return pots.firstOrNull { it.key.id == id }
            val name = clean(row.batchText("container")) ?: return null
            return pots.firstOrNull { sameName(it.data.batchText("name"),name) } ?: pots.firstOrNull { it.key.id == containerId(name) }
        }
        val lastUse = batches.mapNotNull { batch -> pot(batch.data)?.let { it.key.id to time(batch,"updatedAt") } }
            .groupBy({it.first},{it.second}).mapValues { it.value.max() }
        fun names(names: List<String>) = names.distinctBy(DotNetText::ignoreCaseKey).sortedBy { it.sortName(language) }
        val choices = plants.sortedWith(compareBy({it.livesElsewhere},{it.displayName(language).sortName(language)}))
            .map { p -> BatchParent(p.id,p.displayName(language),p.livesElsewhere,plantRows.first { it.key.id == p.id }.data.batchText("livesWith")) }
        return BatchFormData(start,old,choices,Room.list(places,plants,standing,language),location,sellerText,
            pot(start)?.data?.batchText("name") ?: start.batchText("container"),
            if (old == null) 0 else plantRows.count { it.data.batchId("fromPropagationId") == old.key.id },
            liveSellers.sortedWith(compareByDescending<RawRecord> { uses[it.key.id] ?: 0 }.thenBy { it.data.batchText("name").orEmpty().sortName(language) })
                .map { it.data.batchText("name").orEmpty() },
            pots.sortedWith(compareByDescending<RawRecord> { lastUse[it.key.id] ?: MIN_INSTANT }.thenBy { it.data.batchText("name").orEmpty().sortName(language) }),
            live("soilMixes").filter { !it.data.batchPresent("retiredOn") || it.key.id == start.batchId("soilMixId") },
            live("soilBatches"),live("batchMixings"),names(batches.mapNotNull { it.data.batchText("experiment")?.trim()?.ifEmpty { null } }),
            names((plantRows+batches).flatMap { PlantRecordRules.labels(it.data.batchList("traits")) }),wish,wishes,plantRows,batches,
            BatchFormRules.initialSections(start,new,numbers.any { !it.isNullOrBlank() },sellerText,location,request.field), seller(start) != null, pot(start) != null,
            personalSettings().filterNot { it.data.batchPresent("deletedAt") }.maxByOrNull { time(it,"updatedAt") }?.data?.batchText("lengths") == "Inches",places)
    }

    private enum class SeedUnit { Seeds, Grams }

    private fun seedCount(lot: JsonObject): Int {
        // SeedLot uses the tolerant nullable converter. Unknown names and non-string JSON values mean no unit.
        val unit = lot.webField("amountUnit").string?.let { DotNetEnum.parse(it,SeedUnit.entries) }
        if (unit == SeedUnit.Grams) return 1
        val amount = storedDecimal(lot.webField("amount")) ?: return 1
        if (compareDecimal(amount,"1") < 0 || compareDecimal(amount,"2147483647") > 0) return 1
        val whole = amount.substringBefore('.').toInt()
        val fraction = amount.substringAfter('.', "").trimEnd('0')
        return if (fraction.isNotEmpty() && (fraction > "5" || fraction == "5" && whole % 2 == 1)) whole + 1 else whole
    }
}
