package app.stikling.core.today

import app.stikling.core.model.inAnyCase
import app.stikling.core.sync.updatedToPass
import app.stikling.core.care.CareKind
import app.stikling.core.care.CareLog
import app.stikling.core.care.FeedWithWatering
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.EMPTY_ID
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.guid
import app.stikling.core.sync.hasValue
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.time.Duration.Companion.seconds

data class PlantCareBatch(val count: Int, val writes: List<RecordWrite>)

/**
 * Pass a fresh snapshot of the collection's plants, careLogs, feeds, products and ownCareKinds.
 * Each call plans one action against that snapshot. Only the caller applies the returned writes.
 */
class PlantCareWrites(
    private val context: WriteContext,
    private val role: CollectionRole,
    stored: List<RawRecord>,
) {
    private val person = context.createdBy?.let(::id)
    private val today = context.now.toLocalDateTime(context.zone).date
    private val stamp = PlantLogMoment(context.now).wire()
    private val records = stored.groupBy { it.key.kind }
    private val storedKeys by lazy { stored.mapTo(mutableSetOf()) { it.key } }
    private val logs by lazy { live("careLogs") }
    private val plants by lazy { live("plants") }
    private val feeds by lazy { live("feeds") }
    private val products by lazy { live("products") }
    private val ownKinds by lazy { live("ownCareKinds") }
    private val byPlant by lazy {
        val reader = RecordReader(context.zone)
        logs.values.mapNotNull { reader.decode<CareLog>(it.data) }.groupBy { it.plantId }
    }

    init {
        require(context.space.owner == RecordOwner.Collection && stored.all { it.key.space == context.space })
    }

    private fun live(kind: String) = records[kind].orEmpty()
        .filter { record -> record.data.webField("deletedAt").let { it == null || it == JsonNull } }
        .associateBy { it.key.id }

    private fun id(value: String) = requireNotNull(guid(value)).also { require(it != EMPTY_ID) }

    private fun permit() {
        require(role == CollectionRole.Editor || role == CollectionRole.Helper && person != null)
    }

    private fun checkOwner(row: RawRecord) {
        require(HelperSync.maySend("careLogs", row.json, person.orEmpty(), role))
    }

    /** A single log keeps the text as given. The batch form trims it first. */
    fun log(plantId: String, entry: PlantCareEntry): List<RecordWrite> {
        permit()
        val plant = id(plantId)
        return plan(plant, entry).flatMap { saveNew(plant, it) }
    }

    /** Saving a live entry again still records notable care, but cannot trigger a second feed. */
    fun log(existingId: String): List<RecordWrite> {
        permit()
        val row = requireNotNull(logs[id(existingId)])
        val edit = saveEdit(row, JsonObject(emptyMap()))
        val plant = id(requireNotNull(row.dataAsRead()["plantId"].string))
        return listOfNotNull(edit, history(plant, PlantCareEntry.read(row.data)))
    }

    fun logMany(plantIds: List<String>, entry: PlantCareEntry): PlantCareBatch {
        permit()
        val tidy = entry.tidy()
        val ids = plantIds.map(::id).distinct()
        val planned = ids.map { it to plan(it, tidy) }
        return PlantCareBatch(ids.size, planned.flatMap { (plant, entries) ->
            entries.flatMap { saveNew(plant, it) }
        })
    }

    fun logReservoir(
        plantId: String, level: Int, danish: Boolean, on: LocalDate = today, notes: String? = null,
    ) = log(plantId, PlantCareEntry(on, CareKind.Rotated, ownKindId = PlantCareEntry.RESERVOIR_ID,
        ownKindName = if (danish) "Vandstand" else "Reservoir level", reservoirLevel = level, notes = cleanCareText(notes)))

    private fun plan(plant: String, entry: PlantCareEntry): List<PlantCareEntry> {
        val result = mutableListOf(entry)
        if (entry.kind == CareKind.Watered || entry.kind == CareKind.ToppedUp && entry.products.isEmpty()) {
            val due = dueFeed(plant, entry.occurredOn)
            if (due != null) {
                val doses = checkNotNull(due.webField("products")).jsonArray.map {
                    val dose = it.jsonObject.inAnyCase(doseFields)
                    val product = guid(dose["productId"].string)?.let { key -> products[key] }
                    careDose(dose, cleanCareText(product?.data?.webField("name").string))
                }
                val feedId = guid(due.webField("id").string)
                val name = cleanCareText(due.webField("name").string)
                if (entry.kind == CareKind.ToppedUp) {
                    result[0] = entry.copy(products = doses, feedId = feedId, feedName = name)
                } else if (doses.all(::validDose)) {
                    result += PlantCareEntry(entry.occurredOn, CareKind.Fertilised, products = doses, feedId = feedId, feedName = name)
                }
            }
        }
        result.forEach { it.validate(today) }
        return result
    }

    private fun dueFeed(plant: String, day: LocalDate): JsonObject? {
        val data = plants[plant]?.data ?: return null
        val feed = feeds[guid(data.webField("wateringFeedId").string) ?: return null]?.data ?: return null
        if (feed.webField("products")?.jsonArray.isNullOrEmpty()) return null
        val every = data.webField("wateringFeedEvery")?.jsonPrimitive?.intOrNull
        return feed.takeIf { FeedWithWatering.isDue(byPlant[plant].orEmpty(), day, every) }
    }

    private fun saveNew(plant: String, entry: PlantCareEntry): List<RecordWrite> = buildList {
        val fields = buildJsonObject {
            put("createdBy", JsonPrimitive(person))
            put("plantId", plant)
            put("occurredOn", entry.occurredOn.toString())
            put("kind", entry.kind.name)
            put("moisture", JsonPrimitive(entry.moisture))
            put("products", JsonArray(entry.products.map { careDose(it) }))
            put("feedId", JsonPrimitive(entry.feedId?.let { requireNotNull(guid(it)) }))
            put("feedName", JsonPrimitive(entry.feedName))
            put("waterLitres", entry.waterLitres.number())
            put("ec", entry.ec.number())
            put("ph", entry.ph.number())
            put("ownKindId", JsonPrimitive(entry.ownKindId?.let { requireNotNull(guid(it)) }))
            put("ownKindName", JsonPrimitive(entry.ownKindName))
            put("reservoirLevel", JsonPrimitive(entry.reservoirLevel))
            put("harvestAmount", entry.harvestAmount.number())
            put("harvestUnit", JsonPrimitive(entry.harvestUnit?.name))
            put("notes", JsonPrimitive(entry.notes))
            put("outerPotEmptiedAt", JsonNull)
            put("id", id(context.newId()))
            put("createdAt", stamp)
            put("updatedAt", stamp)
            put("deletedAt", JsonNull)
        }
        require(entry.extra.keys.none { key -> fields.keys.any { it.equals(key, ignoreCase = true) } })
        val row = RawRecord.read(context.space, "careLogs", JsonObject(fields + entry.extra).toString())
        require(row.key !in storedKeys)
        add(RecordWrite.New(row))
        history(plant, entry)?.let { add(it) }
    }

    private fun history(plant: String, entry: PlantCareEntry): RecordWrite.New? {
        if (role != CollectionRole.Editor) return null
        val own = entry.ownKindId?.let { ownKinds[id(it)]?.data }
        return careHistory(context, plant, entry, own)?.also { write ->
            require(write.record.key !in storedKeys)
        }
    }

    /** An amount without a unit keeps the one that is stored, when that is one from a newer version. */
    fun update(logId: String, changes: PlantCareEntry): RecordWrite.Edit {
        permit()
        val row = requireNotNull(logs[id(logId)])
        val stored = row.dataAsRead()["harvestUnit"]?.takeUnless { it == JsonNull }
        // Unknown as the page and Core read it, so another letter case is unknown too
        val keepsUnit = changes.harvestAmount != null && changes.harvestUnit == null && stored != null &&
            stored.string?.let { DotNetEnum.parse(it, HarvestUnit.entries) } == null
        val fields = changes.corrections()
        return saveEdit(row, if (keepsUnit) JsonObject(fields - "harvestUnit") else fields, keepsUnit)
    }

    fun markOuterPotEmptied(logIds: List<String>): List<RecordWrite> {
        permit()
        return logIds.map(::id).distinct().mapNotNull { key ->
            val row = logs[key] ?: return@mapNotNull null
            if (row.dataAsRead().hasValue("outerPotEmptiedAt")) return@mapNotNull null
            saveEdit(row, buildJsonObject { put("outerPotEmptiedAt", stamp) })
        }
    }

    private fun saveEdit(row: RawRecord, fields: JsonObject, keepsUnit: Boolean = false): RecordWrite.Edit {
        checkOwner(row)
        val data = row.dataAsRead()
        id(requireNotNull(data["plantId"].string))
        // The rest is checked as with any unit
        PlantCareEntry.read(JsonObject(data + fields)).let { if (keepsUnit) it.copy(harvestUnit = HarvestUnit.Grams) else it }.validate(today)
        val edits = fields.flatMap { (key, value) -> row.data.setEdits(key, value) }.toMutableList()
        edits += row.data.setEdits("updatedAt", nextStamp(row.data))
        if (created(data) == MIN_INSTANT) {
            edits += row.data.setEdits("createdAt", JsonPrimitive(stamp))
            if (!data.hasValue("createdBy") && person != null) edits += row.data.setEdits("createdBy", JsonPrimitive(person))
        }
        return RecordWrite.Edit(row.key, edits)
    }

    fun delete(logId: String): List<RecordWrite> {
        permit()
        return listOfNotNull(logs[id(logId)]?.let(::remove))
    }

    fun undoWatering(logId: String): List<RecordWrite> {
        permit()
        val row = logs[id(logId)] ?: return emptyList()
        val watering = row.dataAsRead()
        val kind = watering["kind"].string ?: "Watered"
        if (kind.equals("ToppedUp", ignoreCase = true)) return listOf(remove(row))
        if (!kind.equals("Watered", ignoreCase = true)) return emptyList()
        val at = created(watering)
        val plant = guid(watering["plantId"].string)
        val withIt = logs.values.filter { log ->
            val data = log.dataAsRead()
            data["kind"].string.equals("Fertilised", ignoreCase = true) && data.hasValue("feedId") &&
                guid(data["plantId"].string) == plant && data["occurredOn"] == watering["occurredOn"] &&
                (created(data) - at).absoluteValue <= 5.seconds
        }
        return listOf(remove(row)) + withIt.map(::remove)
    }

    private fun remove(row: RawRecord): RecordWrite.Edit {
        checkOwner(row)
        val next = nextStamp(row.data)
        return RecordWrite.Edit(row.key, row.data.setEdits("updatedAt", next) + row.data.setEdits("deletedAt", next))
    }

    private fun created(data: JsonObject) = timestamp(data["createdAt"].string, context.zone) ?: MIN_INSTANT

    private fun nextStamp(data: JsonObject): JsonPrimitive {
        val old = updatedToPass(data, now = context.now, zone = context.zone)
        val next = SyncRules.nextUpdatedAt(timestamp(old, context.zone) ?: MIN_INSTANT, context.now)
        val offset = if (next > context.now && old != null) {
            Regex("([+-][0-9]{2}:[0-9]{2})$").find(old)?.value?.let(UtcOffset::parse)
        } else null
        return JsonPrimitive(PlantLogMoment(next, offset ?: UtcOffset.ZERO).wire())
    }
}
