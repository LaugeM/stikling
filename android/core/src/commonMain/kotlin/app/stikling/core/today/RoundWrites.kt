package app.stikling.core.today

import app.stikling.core.sync.guid
import app.stikling.core.sync.nextUpdatedPast
import app.stikling.core.care.*
import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.offsetAt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Instant

/** One write for a RecordStore: a new record for saveLocal, or edits for edit. */
sealed interface RecordWrite {
    data class New(val record: RawRecord) : RecordWrite
    data class Edit(val key: RecordKey, val edits: List<JsonEdit>) : RecordWrite
}

/** Who writes and when. createdBy is the signed-in person's id, null with no account. */
data class WriteContext(
    val space: RecordSpace,
    val now: Instant,
    val zone: TimeZone,
    val createdBy: String?,
    val newId: () -> String,
)

/**
 * The records each answer on the watering round writes, as the web app writes them, so a collection
 * can be used on both. New records have the fields and the field order `System.Text.Json` gives the C#
 * entity, and an edit sets only the fields it changes, so fields this version doesn't know stay.
 *
 * The web refuses a care log that fails `CareLog.Validate(Today)`. For what the round writes only the day
 * can fail it, and the round always logs today, so there is nothing to check here beyond the reading's range.
 * Watering is not a notable kind, so unlike `CareService.RecordAsync` nothing is added to the history.
 */
object RoundWrites {
    /** WateringAnswers.WaterAsync: the care log for the plant's watering form, and the feed when it is due. */
    fun water(
        plant: Plant,
        form: WateringForm,
        day: LocalDate,
        data: TodayData,
        products: List<RawRecord>,
        context: WriteContext,
    ): List<RecordWrite> {
        val kind = WateringForms.doneKind(form)
        var feed: Feed? = null
        var doses = emptyList<JsonObject>()
        val feedId = plant.wateringFeedId
        if (feedId != null) {
            val found = data.feeds.firstOrNull { it.id == feedId && !it.isDeleted && it.products.isNotEmpty() }
            val logs = data.careLogs.filter { it.plantId == plant.id }
            if (found != null && FeedWithWatering.isDue(logs, day, plant.wateringFeedEvery)) {
                val planned = FeedWithWatering.doses(found, products)
                // The web leaves out a feed entry that doesn't pass CareLog.Validate, and refuses a topping up with doses
                // that don't. Here both are logged without the feed, so a water is never refused for a bad dose.
                if (FeedWithWatering.valid(planned)) {
                    feed = found
                    doses = planned
                }
            }
        }
        return wateringEntries(plant.id, kind, day, feed, doses, context)
    }

    /** CareService.LogWateringAsync: the list logs exactly the feed shown, even when that means no feed. */
    fun waterWithFeed(
        plantId: String, form: WateringForm, day: LocalDate, feed: Feed?, products: List<RawRecord>, context: WriteContext,
    ): List<RecordWrite> {
        val chosen = feed?.takeIf { !it.isDeleted && it.products.isNotEmpty() }
        val doses = chosen?.let { FeedWithWatering.doses(it, products) }.orEmpty()
        require(FeedWithWatering.valid(doses))
        return wateringEntries(plantId, WateringForms.doneKind(form), day, chosen, doses, context)
    }

    private fun wateringEntries(
        plantId: String, kind: CareKind, day: LocalDate, feed: Feed?, doses: List<JsonObject>, context: WriteContext,
    ): List<RecordWrite> {
        val feedName = feed?.name?.trim()?.takeIf { it.isNotEmpty() }

        val entry = careLog(context, plantId, day, kind, moisture = null,
            products = if (kind == CareKind.ToppedUp) doses else emptyList(),
            feedId = if (kind == CareKind.ToppedUp) feed?.id else null,
            feedName = if (kind == CareKind.ToppedUp) feedName else null)
        val writes = mutableListOf<RecordWrite>(RecordWrite.New(entry))
        if (feed != null && kind == CareKind.Watered) {
            writes += RecordWrite.New(careLog(context, plantId, day, CareKind.Fertilised, moisture = null,
                products = doses, feedId = feed.id, feedName = feedName))
        }
        return writes
    }

    /** WateringAnswers.ReadingAsync. replacing is today's earlier reading as stored, or null. */
    fun reading(plantId: String, value: Int, replacing: RawRecord?, day: LocalDate, context: WriteContext): RecordWrite {
        require(value in 0..10) { "A meter reading is 0 to 10." }
        if (replacing != null && isEarlierReading(replacing, plantId)) {
            val stamp = JsonPrimitive(nextUpdatedAt(replacing, context.now, context.zone))
            return RecordWrite.Edit(replacing.key,
                replacing.data.setEdits("moisture", JsonPrimitive(value)) + replacing.data.setEdits("updatedAt", stamp))
        }
        return RecordWrite.New(careLog(context, plantId, day, CareKind.MoistureReading, moisture = value,
            products = emptyList(), feedId = null, feedName = null))
    }

    /**
     * TimelineService.LookedOverAsync for a plant or a propagation. [wait] is the put-off saved with it. When that one is
     * dated ahead of the clock, the entry gets the same updatedAt, so a later visit can tell that they belong together.
     */
    fun lookedOver(subject: Subject, context: WriteContext, wait: RecordWrite? = null): RecordWrite {
        val type = when (subject) {
            is Plant -> "Plant"
            is Propagation -> "Propagation"
        }
        val stamp = RecordStamp.text(context.now)
        val fields = linkedMapOf(
            "createdBy" to (context.createdBy?.let(::JsonPrimitive) ?: JsonNull),
            "subjectType" to JsonPrimitive(type),
            "subjectId" to JsonPrimitive(subject.id),
            // GetLocalNow(): the same moment, written with the offset the device zone has then
            "occurredAt" to JsonPrimitive(RecordStamp.text(context.now, context.zone.offsetAt(context.now))),
            "kind" to JsonPrimitive("Change"),
            // The English text saved with the entry, and the same line as a template for other languages
            "text" to JsonPrimitive("Looked over"),
            "lines" to JsonArray(listOf(JsonObject(mapOf("key" to JsonPrimitive("LookedOver"), "args" to JsonArray(emptyList()))))),
            "event" to JsonPrimitive("LookedOver"),
            "failReason" to JsonNull,
            "count" to JsonNull,
            "price" to JsonNull,
            "photoIds" to JsonArray(emptyList()),
            "relatedType" to JsonNull,
            "relatedId" to JsonNull,
            "pestCaseId" to JsonNull,
            "pestTreatmentId" to JsonNull,
            "comesBackOn" to JsonNull,
            "cameBackDoneOn" to JsonNull,
            "mentions" to JsonNull,
            "edits" to JsonArray(emptyList()),
            "id" to JsonPrimitive(context.newId()),
            "createdAt" to JsonPrimitive(stamp),
            "updatedAt" to (wait?.aheadOf(context) ?: JsonPrimitive(stamp)),
            "deletedAt" to JsonNull,
        )
        return RecordWrite.New(RawRecord.read(context.space, RecordKinds.timeline.name, JsonObject(fields).toString()))
    }

    /**
     * Soft delete of a stored record (care log or timeline entry), as the web repository's DeleteAsync. Empty when
     * already deleted. A looked over entry has no measurements, and the round writes none, so unlike
     * `TimelineService.RemoveAsync` only the entry is deleted.
     */
    fun delete(record: RawRecord, context: WriteContext): List<RecordWrite> {
        if (record.isDeleted()) return emptyList()
        val stamp = JsonPrimitive(nextUpdatedAt(record, context.now, context.zone))
        return listOf(RecordWrite.Edit(record.key,
            record.data.setEdits("updatedAt", stamp) + record.data.setEdits("deletedAt", stamp)))
    }

    /** PutOffService.PutOffAsync. existing is the stored put-off with PutOffs.id(key), or null. */
    fun putOff(key: String, until: LocalDate, existing: RawRecord?, context: WriteContext): RecordWrite {
        // A deleted put-off is not found by the web repository, so a new record takes its place
        if (existing != null && !existing.isDeleted()) {
            return RecordWrite.Edit(existing.key, listOf(
                JsonEdit.Set(field("until"), JsonPrimitive(until.toString())),
                JsonEdit.Set(field("updatedAt"), JsonPrimitive(nextUpdatedAt(existing, context.now, context.zone))),
            ))
        }
        val stamp = RecordStamp.text(context.now)
        // A put-off has no createdBy, and its id comes from the key
        val fields = linkedMapOf(
            "key" to JsonPrimitive(key),
            "until" to JsonPrimitive(until.toString()),
            "id" to JsonPrimitive(PutOffs.id(key)),
            "createdAt" to JsonPrimitive(stamp),
            "updatedAt" to JsonPrimitive(stamp),
            "deletedAt" to JsonNull,
        )
        return RecordWrite.New(RawRecord.read(context.space, RecordKinds.putOffs.name, JsonObject(fields).toString()))
    }

    /** The updatedAt an edit gives, when it is ahead of the clock because the version before it is. */
    private fun RecordWrite.aheadOf(context: WriteContext): JsonElement? =
        ((this as? RecordWrite.Edit)?.edits?.lastOrNull { it.path == field("updatedAt") } as? JsonEdit.Set)?.value
            ?.takeIf { value -> timestamp(value.string, context.zone)?.let { it > context.now } == true }

    private fun field(name: String) = listOf<JsonStep>(JsonStep.Field(name))

    // WateringAnswers.ReadingAsync: only a live reading of the same plant is changed
    private fun isEarlierReading(record: RawRecord, plantId: String): Boolean {
        val data = record.dataAsRead()
        fun text(name: String) = (data[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val kind = text("kind")?.let { DotNetEnum.parse(it, CareKind.entries, ignoreCase = true) }
        return !record.isDeleted() &&
            kind == CareKind.MoistureReading &&
            guid(text("plantId"))?.let { it == guid(plantId) } == true
    }

    // Entity.TouchUpdatedAt: one tick past the stored text when the clock is behind it, the clock when it is more than a day ahead
    private fun nextUpdatedAt(stored: RawRecord, now: Instant, zone: TimeZone): String =
        RecordStamp.text(nextUpdatedPast(stored.data, now, zone))

    // The fields in the order System.Text.Json writes CareLog: its own, then Entity's
    private fun careLog(
        context: WriteContext,
        plantId: String,
        day: LocalDate,
        kind: CareKind,
        moisture: Int?,
        products: List<JsonObject>,
        feedId: String?,
        feedName: String?,
    ): RawRecord {
        val stamp = RecordStamp.text(context.now)
        val fields = linkedMapOf(
            "createdBy" to (context.createdBy?.let(::JsonPrimitive) ?: JsonNull),
            "plantId" to JsonPrimitive(plantId),
            "occurredOn" to JsonPrimitive(day.toString()),
            "kind" to JsonPrimitive(kind.name),
            "moisture" to (moisture?.let(::JsonPrimitive) ?: JsonNull),
            "products" to JsonArray(products),
            "feedId" to (feedId?.let(::JsonPrimitive) ?: JsonNull),
            "feedName" to (feedName?.let(::JsonPrimitive) ?: JsonNull),
            "waterLitres" to JsonNull,
            "ec" to JsonNull,
            "ph" to JsonNull,
            "ownKindId" to JsonNull,
            "ownKindName" to JsonNull,
            "reservoirLevel" to JsonNull,
            "harvestAmount" to JsonNull,
            "harvestUnit" to JsonNull,
            "notes" to JsonNull,
            "outerPotEmptiedAt" to JsonNull,
            "id" to JsonPrimitive(context.newId()),
            "createdAt" to JsonPrimitive(stamp),
            "updatedAt" to JsonPrimitive(stamp),
            "deletedAt" to JsonNull,
        )
        return RawRecord.read(context.space, RecordKinds.careLogs.name, JsonObject(fields).toString())
    }
}
