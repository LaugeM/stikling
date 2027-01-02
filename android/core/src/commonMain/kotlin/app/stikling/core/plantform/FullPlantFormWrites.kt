package app.stikling.core.plantform

import app.stikling.core.model.PlantStatus
import app.stikling.core.storage.*
import app.stikling.core.sync.*
import app.stikling.core.today.PlantLogMoment
import app.stikling.core.today.PlantLogPhoto
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.atTime
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.time.Duration.Companion.seconds

/**
 * `PlantService.CreateAsync` and `UpdateAsync` with every field of a plant. A new record has the fields and
 * the field order the web app writes, and an edit sets only the fields it changes, so fields this version
 * doesn't know stay. Only an editor of the collection may write. A refusal is an [IllegalArgumentException]
 * with "role", "record", "deleted", "field", "format" or "invalid", and then nothing is written.
 *
 * The caller applies the writes together, so a create or an edit is never saved halfway.
 */
object FullPlantFormWrites {
    private val stamps = setOf("id", "createdAt", "updatedAt", "deletedAt")

    /** The fields the status sheet on the plant's page sets. */
    private val sheet = setOf("status", "causeOfDeath", "leftBecause", "getAgain", "getAgainWhy", "leftTo", "leftFor",
        "soldPrice", "potsTaken")

    /**
     * A new plant. [fields] holds what the form set, and the rest gets the defaults. Fields this version
     * doesn't know are kept after the others. [photos] are the ones already saved for the plant.
     */
    fun create(fields: JsonObject, photos: List<PlantLogPhoto>, role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
        permit(role, ctx)
        require(fields.keys.none { it in stamps }) { "field" }
        val known = fields.filterKeys { it in PlantRecordRules.changeable }
        require(known.all { (key, value) -> PlantRecordRules.fits(key, value) }) { "format" }
        require(photos.all { guid(it.id) == it.id }) { "format" }

        val plant = LinkedHashMap<String, JsonElement>(PlantRow.defaults)
        plant.putAll(known)
        if (photos.isNotEmpty() && PlantRow(plant).text("coverPhotoId") == null)
            plant["coverPhotoId"] = JsonPrimitive(photos.maxBy { it.takenAt.instant }.id)
        val today = today(ctx)
        // The form checks what was typed, and the repository checks what is saved
        require(PlantRecordRules.valid(PlantRow(plant), null, today)) { "invalid" }
        PlantRecordRules.normalize(plant, numberChanged = true)
        require(PlantRecordRules.valid(PlantRow(plant), null, today)) { "invalid" }

        val id = ctx.newId()
        val stamp = JsonPrimitive(formStamp(ctx.now))
        plant["id"] = JsonPrimitive(id)
        plant["createdAt"] = stamp
        plant["updatedAt"] = stamp
        plant.putAll(fields.filterKeys { it !in PlantRecordRules.changeable })
        val row = PlantRow(plant)

        return buildList {
            add(RecordWrite.New(RawRecord.read(ctx.space, RecordKinds.plants.name, JsonObject(plant).toString())))
            add(entry(id, addedAt(row, photos, ctx), "Created", PlantHistoryLines.first(row), ctx))
            photos.groupBy { localDay(it.takenAt, ctx) }.values.forEach { group ->
                add(entry(id, group.maxBy { it.takenAt.instant }.takenAt, "Photo", null, ctx, photoIds = group.map { it.id }))
            }
        }
    }

    /**
     * The edit form. [changes] holds the fields the person changed, and [before] is the stored plant.
     * An edit with no changes still moves the plant's time, as saving the form does.
     */
    fun edit(before: RawRecord, changes: JsonObject, lookups: PlantLookups, role: CollectionRole,
             ctx: WriteContext): List<RecordWrite> {
        val draft = draft(plantAsRead(before), changes, PlantRecordRules.changeable, role, ctx)
        // The form checks the plant before the rules clear anything
        require(PlantRecordRules.valid(PlantRow(draft), before.key.id, today(ctx))) { "invalid" }
        return update(before, draft, lookups, ctx)
    }

    /**
     * The status sheet on the plant's page: saves the change and gives the plants in its pot the new status.
     * [others] are the stored plants of the collection. Like the web page, it names no pots or places.
     */
    fun setStatus(plant: RawRecord, changes: JsonObject, plants: List<RawRecord>, role: CollectionRole,
                  ctx: WriteContext): List<RecordWrite> {
        val before = plantAsRead(plant)
        val others = plants.map(::plantAsRead)
        val draft = draft(before, changes, sheet, role, ctx)
        val writes = update(before, draft, PlantLookups(), ctx)
        val saved = PlantRow(applied(before, writes))
        val was = PlantRow(before.data).statusNumber
        val potted = others.filter { other ->
            require(other.key.space == ctx.space && other.key.kind == RecordKinds.plants.name) { "record" }
            val row = PlantRow(other.data)
            other.data["deletedAt"].let { it == null || it == JsonNull } && other.key.id != before.key.id &&
                row.id("pottedWithPlantId") == before.key.id && row.statusNumber == was && row.statusNumber != saved.statusNumber
        }.sortedBy { it.key.id }

        return writes + potted.flatMap { other ->
            require(PlantRecordRules.readable(other.data)) { "record" }
            val follow = LinkedHashMap<String, JsonElement>(other.data)
            follow["status"] = JsonPrimitive(saved.status.name)
            follow["potsTaken"] = JsonPrimitive("None")
            for (key in listOf("leftTo", "leftFor", "causeOfDeath")) follow[key] = JsonPrimitive(saved.text(key))
            follow["leftBecause"] = JsonPrimitive(saved.tolerant("leftBecause", LeftBecauseName.entries)?.name)
            follow["getAgain"] = JsonPrimitive(saved.tolerant("getAgain", GetAgainName.entries)?.name)
            follow["getAgainWhy"] = JsonPrimitive(saved.text("getAgainWhy"))
            update(other, follow, PlantLookups(), ctx)
        }
    }

    private fun permit(role: CollectionRole, ctx: WriteContext) {
        require(role == CollectionRole.Editor && ctx.space.owner == app.stikling.core.storage.RecordOwner.Collection) { "role" }
    }

    private fun draft(before: RawRecord, changes: JsonObject, allowed: Set<String>, role: CollectionRole,
                      ctx: WriteContext): MutableMap<String, JsonElement> {
        permit(role, ctx)
        require(before.key.space == ctx.space && before.key.kind == RecordKinds.plants.name) { "record" }
        require(before.data["deletedAt"].let { it == null || it == JsonNull }) { "deleted" }
        require(PlantRecordRules.readable(before.data)) { "record" }
        require(changes.keys.all { it in allowed }) { "field" }
        require(changes.all { (key, value) -> PlantRecordRules.fits(key, value, before.data[key]) }) { "format" }
        return LinkedHashMap<String, JsonElement>(before.data).apply { putAll(changes) }
    }

    /** `PlantService.UpdateAsync`: the rules in its order, the repository's check and the history. */
    internal fun update(record: RawRecord, after: MutableMap<String, JsonElement>, lookups: PlantLookups,
                       ctx: WriteContext): List<RecordWrite> {
        val stored = plantAsRead(record).data
        val before = PlantRow(stored)
        val today = today(ctx)
        fun set(key: String, value: String?) { after[key] = JsonPrimitive(value) }
        fun clear(vararg keys: String) = keys.forEach { after[it] = JsonNull }

        PlantRecordRules.normalize(after, numberChanged = PlantRow(after).text("collectionNumber") != before.text("collectionNumber"))
        val row = PlantRow(after)
        // The day it died, left or came back is what the year in review reads
        if (before.statusNumber != row.statusNumber) set("statusSince", today.toString())
        // A new way of watering starts the watering history over
        if (wateringForm(before, lookups) != wateringForm(row, lookups)) set("wateringSince", today.toString())
        // Only a plant that left can take pots, and only the ones it has
        val taken = when {
            !row.hasLeft -> "None"
            row.potsTaken == "All" && row.text("outerPotId") != null -> "All"
            row.potsTaken != "None" && row.text("innerPotId") != null -> "Inner"
            else -> "None"
        }
        if (taken != row.potsTaken) set("potsTaken", taken)
        // A plant that is only out because it lives elsewhere keeps these, for when it is ticked back
        val onlyElsewhere = row.flag("livesElsewhere") && !row.gone && row.text("pottedWithPlantId") == null
        if (!row.inCollection && !onlyElsewhere)
            clear("dormantSince", "quarantinedSince", "quarantineDays", "attention", "attentionLater")
        if (row.status != PlantStatus.Died) clear("leftBecause")
        val reason = row.tolerant("leftBecause", LeftBecauseName.entries)
        set("causeOfDeath", formText(row.text("causeOfDeath"))
            .takeIf { row.status == PlantStatus.Died && reason != LeftBecauseName.Culled && reason != LeftBecauseName.LostTrack })
        if (row.gone && row.tolerant("getAgain", GetAgainName.entries) != null)
            set("getAgainWhy", formText(row.text("getAgainWhy")))
        else clear("getAgain", "getAgainWhy")
        set("leftTo", formText(row.text("leftTo")).takeIf { row.hasLeft })
        set("leftFor", formText(row.text("leftFor")).takeIf { row.hasLeft })
        require(row.number("soldPrice").let { it == null || it >= 0 }) { "invalid" }
        if (row.status != PlantStatus.Sold) clear("soldPrice")
        require(PlantRecordRules.valid(row, record.key.id, today)) { "invalid" }

        val created = (stored["createdAt"] as? JsonPrimitive)?.contentOrNull
        if ((timestamp(created, ctx.zone) ?: formEpoch) == formEpoch) set("createdAt", formStamp(ctx.now))
        set("updatedAt", updatedPast(stored, ctx))
        // A field the record lacks is only written when it gets another value than the default
        val edits = after.filter { (key, value) -> value != (stored[key] ?: PlantRow.defaults[key]) }
            .map { (key, value) -> JsonEdit.Set(listOf(JsonStep.Field(key)), value) }

        val now = PlantLogMoment(ctx.now)
        var lines = PlantHistoryLines.changes(before, row, lookups)
        if (lines.isNotEmpty() && before.id("placeId") != row.id("placeId"))
            lines = lines + PlantHistoryLines.lamps(before.id("placeId"), row.id("placeId"), lookups)
        return buildList {
            add(RecordWrite.Edit(record.key, edits))
            if (lines.isNotEmpty()) add(entry(record.key.id, now, "Change", lines, ctx))
            PlantHistoryLines.identified(before, row)?.let {
                add(entry(record.key.id, now, "Change", listOf(it), ctx, event = "Identified"))
            }
        }
    }

    private fun applied(record: RawRecord, writes: List<RecordWrite>) =
        record.edit(writes.filterIsInstance<RecordWrite.Edit>().single { it.key == record.key }.edits).data

    private enum class WateringForm { TopWatered, Reservoir, InWater }

    private fun wateringForm(plant: PlantRow, lookups: PlantLookups): WateringForm {
        fun selfWatering(key: String) = plant.id(key)?.let(lookups.selfWatering) == true
        return when (plant.medium.name) {
            "Water" -> WateringForm.InWater
            "Leca", "Pon", "CormRiser" -> WateringForm.Reservoir
            else -> if (plant.flag("waterInOuterPot") || selfWatering("innerPotId") || selfWatering("outerPotId"))
                WateringForm.Reservoir else WateringForm.TopWatered
        }
    }

    private fun today(ctx: WriteContext) = ctx.now.toLocalDateTime(ctx.zone).date
    private fun localDay(moment: PlantLogMoment, ctx: WriteContext) = moment.instant.toLocalDateTime(ctx.zone).date
    private fun startOf(day: LocalDate, hour: Int, ctx: WriteContext) = day.atTime(hour, 0).toInstant(ctx.zone, TransitionHandler.USE_OFFSET_BEFORE)

    /**
     * The day it was got at noon, now for today, or now in UTC with no day. When a photo from that day is
     * older, the plant comes in just before it, but never on the day before.
     */
    private fun addedAt(plant: PlantRow, photos: List<PlantLogPhoto>, ctx: WriteContext): PlantLogMoment {
        val acquired = plant.looseStart("acquiredOn")
        val started = if (acquired == null) PlantLogMoment(ctx.now) else {
            val at = if (acquired == today(ctx)) ctx.now else startOf(acquired, 12, ctx)
            PlantLogMoment(at, ctx.zone.offsetAt(at))
        }
        val day = localDay(started, ctx)
        val first = photos.map { it.takenAt }.filter { localDay(it, ctx) == day }.minByOrNull { it.instant }
        if (first == null || first.instant >= started.instant) return started
        val earlier = first.copy(instant = first.instant - 1.seconds)
        return if (earlier.instant < startOf(day, 0, ctx)) first else earlier
    }

    internal fun entry(plantId: String, at: PlantLogMoment, kind: String, lines: List<PlantLine>?, ctx: WriteContext,
                      photoIds: List<String> = emptyList(), event: String? = null, relatedPlantId: String? = null): RecordWrite.New {
        val stamp = formStamp(ctx.now)
        val row = buildJsonObject {
            put("createdBy", JsonPrimitive(ctx.createdBy)); put("subjectType", "Plant"); put("subjectId", plantId)
            put("occurredAt", at.wire()); put("kind", kind)
            put("text", JsonPrimitive(lines?.joinToString("\n") { it.english }))
            put("lines", lines?.let { all -> JsonArray(all.map { it.json() }) } ?: JsonNull)
            put("event", JsonPrimitive(event))
            listOf("failReason", "count", "price").forEach { put(it, JsonNull) }
            put("photoIds", JsonArray(photoIds.map(::JsonPrimitive)))
            put("relatedType", if (relatedPlantId == null) JsonNull else JsonPrimitive("Plant"))
            put("relatedId", JsonPrimitive(relatedPlantId))
            listOf("pestCaseId", "pestTreatmentId", "comesBackOn", "cameBackDoneOn", "mentions")
                .forEach { put(it, JsonNull) }
            put("edits", JsonArray(emptyList())); put("id", ctx.newId()); put("createdAt", stamp)
            put("updatedAt", stamp); put("deletedAt", JsonNull)
        }
        return RecordWrite.New(RawRecord.read(ctx.space, RecordKinds.timeline.name, row.toString()))
    }
}
