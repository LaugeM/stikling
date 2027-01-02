package app.stikling.core.propagations

import app.stikling.core.crosses.seedAmountInGrams
import app.stikling.core.storage.webField
import app.stikling.core.model.*
import app.stikling.core.pots.containerId
import app.stikling.core.stock.compareDecimal
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** What the form is opened for: a stored propagation, or a new one from a plant, a seed lot or a wish. */
data class BatchFormRequest(val id: String? = null, val parentId: String? = null, val lotId: String? = null, val wishId: String? = null)

data class BatchParent(val id: String, val name: String, val elsewhere: Boolean, val livesWith: String?)

/** One propagation container. A whole batch uses one, irrespective of how many cuttings remain in it. */
data class CuttingContainerUse(val name: String, val owned: Int, val inUse: Int) {
    val free get() = (owned.coerceAtLeast(0) - inUse).coerceAtLeast(0)
}

/** What only the form for a propagation needs, on top of what every form offers. */
class BatchFormData internal constructor(
    /** The propagation as the form opens. */
    val fields: JsonObject, val original: RawRecord?, val parents: List<BatchParent>,
    val sellerText: String?, val containerText: String?,
    /** The names of the containers, the last used first. */
    val containers: List<String>,
    val experiments: List<String>, val wish: RawRecord?, val wishes: List<RawRecord>,
    val plants: List<RawRecord>, val propagations: List<RawRecord>,
    /** Every collection number in use. */
    val numbers: List<String?>, val sections: BatchFormSections,
    /** The container a propagation is in, by the name it has now. */
    val containerOf: (JsonObject) -> String?,
    internal val zone: TimeZone,
    /** How many plants in the collection were potted up from it. */
    val made: Int = 0,
    private val containerUses: List<CuttingContainerUse> = emptyList(),
) {
    fun cleanContainerName(typed: String?) = clean(typed)
    fun containerUse(typed: String?): CuttingContainerUse? = clean(typed)?.let { needle -> containerUses.firstOrNull { sameName(it.name, needle) } }
    fun matchingContainers(typed: String?): List<String> {
        val needle = clean(typed)
        return containers.filter { needle == null || !sameName(it, needle) && it.contains(needle, ignoreCase = true) }.take(8)
    }
}

/** `PropagationForms.NewAsync` and `EditAsync`. A record that can't be read is left out of what is offered. */
class BatchFormLoader internal constructor(private val read: (String) -> List<RawRecord>, private val zone: TimeZone) {
    /** Null when the propagation is gone. Throws when it holds something this version can't read. */
    fun load(request: BatchFormRequest, role: CollectionRole, today: LocalDate, language: String): BatchFormData? {
        require(BatchFormRules.canEdit(role)) { "Editing a propagation requires edit access." }
        fun live(kind: String) = read(kind).filterNot { it.data.batchPresent("deletedAt") }
        val reader = RecordReader(zone)
        val new = request.id == null
        val plantRows = live("plants")
        val batches = live("propagations")
        val old = request.id?.let { target -> batches.firstOrNull { it.key.id == guid(target) } ?: return null }
        val readable = batches.filter { it === old || readable(it, today) }
        val plants = plantRows.mapNotNull { row -> orNull { reader.decode<Plant>(row.data) }?.let { row to it } }
        val wishes = if (new) live("wishes").filterNot { it.data.batchPresent("gotOn") } else emptyList()
        val wish = wishes.firstOrNull { it.key.id == guid(request.wishId) }
        val lot = if (new && request.lotId != null) live("seedLots").firstOrNull { it.key.id == guid(request.lotId) } else null
        val cross = lot?.data?.batchId("crossId")?.let { id -> live("crosses").firstOrNull { it.key.id == id } }
        val parent = plantRows.firstOrNull { it.key.id == (if (lot == null) guid(request.parentId) else cross?.data?.batchId("podParentPlantId")) }
        val numbers = (plantRows + batches).map { it.data.batchText("collectionNumber") }
        val start = if (old != null) PropagationFormRow.read(JsonObject(emptyMap()), old.data, old.key.id, today, original = true)
            else start(lot, parent, wish, numbers, today)
        val places = Places(read("places").mapNotNull { orNull { reader.decode<Place>(it.data, keepMerges = true) } })

        fun time(row: RawRecord, key: String) = timestamp(row.data.batchText(key), zone) ?: MIN_INSTANT
        val sellerText = batchSeller(read("sellers"), zone, start.batchId("sellerId"), start.batchText("source"))?.data?.batchText("name") ?: start.batchText("source")

        val pots = batchContainers(live("pots"), zone)
        fun pot(row: JsonObject) = batchContainer(pots, row)
        fun container(row: JsonObject) = pot(row)?.data?.batchText("name") ?: row.batchText("container")
        val inContainer = batches.mapNotNull { batch -> pot(batch.data)?.let { it.key.id to batch } }
            .groupBy({ it.first }, { it.second })
        val lastUse = inContainer.mapValues { (_, rows) -> rows.maxOf { time(it, "updatedAt") } }
        val uses = pots.sortedWith(compareByDescending<RawRecord> { lastUse[it.key.id] ?: MIN_INSTANT }
            .thenBy { it.data.batchText("name").orEmpty().sortName(language) }).mapNotNull { row ->
            val name = clean(row.data.batchText("name")) ?: return@mapNotNull null
            val owned = (row.data.webField("owned") as? JsonPrimitive)?.intOrNull ?: 1
            val occupied = inContainer[row.key.id].orEmpty().count {
                it.data.value("stage", PropagationStage.Started) !in listOf(PropagationStage.Done, PropagationStage.Failed)
            }
            CuttingContainerUse(name, owned, occupied)
        }

        return BatchFormData(
            fields = start, original = old,
            parents = plants.sortedWith(compareBy({ it.second.livesElsewhere }, { it.second.displayName(language).sortName(language) }))
                .map { (row, plant) -> BatchParent(plant.id, plant.displayName(language), plant.livesElsewhere, clean(row.data.batchText("livesWith"))) },
            sellerText = sellerText, containerText = container(start),
            containers = uses.map { it.name }, containerUses = uses,
            experiments = batches.mapNotNull { clean(it.data.batchText("experiment")) }.distinctBy(DotNetText::ignoreCaseKey).sortedBy { it.sortName(language) },
            wish = wish, wishes = wishes, plants = plantRows, propagations = readable, numbers = numbers,
            sections = BatchFormRules.initialSections(start, new, numbers.any { !it.isNullOrBlank() }, sellerText, places.nameOf(start.batchId("placeId"))),
            containerOf = ::container, zone = zone,
            made = if (old == null) 0 else plantRows.count { it.data.batchId("fromPropagationId") == old.key.id },
        )
    }

    private fun start(lot: RawRecord?, parent: RawRecord?, wish: RawRecord?, numbers: List<String?>, today: LocalDate) = buildJsonObject {
        put("type", if (lot != null) "Seed" else "Cutting")
        put("medium", if (lot != null) "Soil" else "Water")
        put("initialCount", if (lot != null) seedCount(lot.data) else 1)
        put("stage", "Started")
        put("startedOn", today.toString())
        val source = (lot ?: parent ?: wish)?.data ?: return@buildJsonObject
        for (key in listOf("genus", "species", "cultivar")) put(key, source.webField(key) ?: JsonNull)
        if (lot != null) {
            put("seedLotId", lot.key.id)
            put("source", source.webField("source") ?: JsonNull)
            put("sellerId", source.webField("sellerId") ?: JsonNull)
            if (!source.batchPresent("genus")) put("genus", JsonPrimitive(parent?.data?.batchText("genus")))
            if (!source.batchPresent("species")) put("species", JsonPrimitive(parent?.data
                ?.takeUnless { it.batchText("nameQualifier") in listOf("Sp", "Unknown") }?.batchText("species")))
        } else {
            for (key in listOf("nameQualifier", "nameNote")) put(key, source.webField(key) ?: JsonNull)
            if (source.batchText("genus").isNullOrBlank()) put("nickname", source.webField(if (parent != null) "nickname" else "name") ?: JsonNull)
            if (parent != null) put("placeId", source.webField("placeId") ?: JsonNull)
            else put("source", source.webField("foundAt") ?: JsonNull)
        }
        if (parent != null) {
            put("parentPlantId", parent.key.id)
            put("collectionNumber", JsonPrimitive(BatchFormRules.nextNumber(parent.data.batchText("collectionNumber"), numbers)))
        }
    }

    private inline fun <T> orNull(read: () -> T): T? = try { read() } catch (_: IllegalArgumentException) { null }

    private fun readable(row: RawRecord, today: LocalDate) =
        orNull { PropagationFormRow.read(JsonObject(emptyMap()), row.data, row.key.id, today, original = true) } != null

    private fun seedCount(lot: JsonObject): Int {
        if (seedAmountInGrams(lot.webField("amountUnit"))) return 1
        val amount = storedDecimal(lot.webField("amount")) ?: return 1
        if (compareDecimal(amount, "1") < 0 || compareDecimal(amount, "2147483647") > 0) return 1
        val whole = amount.substringBefore('.').toInt()
        val fraction = amount.substringAfter('.', "").trimEnd('0')
        return if (fraction.isNotEmpty() && (fraction > "5" || fraction == "5" && whole % 2 == 1)) whole + 1 else whole
    }
}

internal fun batchSeller(allSellers: List<RawRecord>, zone: TimeZone, id: String?, source: String?): RawRecord? {
    fun time(row: RawRecord, key: String) = timestamp(row.data.batchText(key), zone) ?: MIN_INSTANT
    val sellerMap = allSellers.associateBy { it.key.id }
    val sellerLinks = MergeTargets(allSellers.map {
        val createdAt = time(it, "createdAt")
        MergeLink(it.key.id, createdAt, it.data.batchPresent("deletedAt"), it.data.batchId("mergedIntoId"), isInferredByCreatedAt(createdAt))
    })
    val liveSellers = authoredFirstByCreatedAt(allSellers.filterNot { it.data.batchPresent("deletedAt") }, { time(it, "createdAt") }, { it.key.id })
    if (id != null) return sellerMap[sellerLinks.find(id)]
    val name = clean(source) ?: return null
    return liveSellers.firstOrNull { sameName(it.data.batchText("name"), name) } ?: sellerMap[sellerLinks.find(sellerId(name))]
}

private fun sameName(text: String?, cleaned: String) = clean(text)?.let(DotNetText::ignoreCaseKey) == DotNetText.ignoreCaseKey(cleaned)

/** Without spaces at the ends, and with one where there are several. */
private fun clean(value: String?) = value?.let {
    buildString {
        var spacePending = false
        for (ch in it) if (DotNetText.isWhiteSpace(ch)) spacePending = isNotEmpty() else {
            if (spacePending) append(' ')
            append(ch)
            spacePending = false
        }
    }.ifEmpty { null }
}

/** The same rename/fallback rules in the form and the read-only profile. Callers give live pots only. */
internal fun batchContainers(live: List<RawRecord>, zone: TimeZone): List<RawRecord> = authoredFirstByCreatedAt(
    live.filter { (it.data.webField("forPropagation") as? JsonPrimitive)?.takeUnless { value -> value.isString }?.booleanOrNull == true },
    { timestamp(it.data.batchText("createdAt"), zone) ?: MIN_INSTANT }, { it.key.id },
)

internal fun batchContainer(pots: List<RawRecord>, row: JsonObject): RawRecord? {
    val id = row.batchId("containerPotId")
    if (id != null) return pots.firstOrNull { it.key.id == id }
    val name = clean(row.batchText("container")) ?: return null
    return pots.firstOrNull { sameName(it.data.batchText("name"), name) } ?: pots.firstOrNull { it.key.id == containerId(name) }
}
