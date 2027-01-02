package app.stikling.core.today

import app.stikling.core.sync.updatedToPass
import app.stikling.core.care.CareKind
import app.stikling.core.care.SubjectType
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.tidy.deletedTogether
import app.stikling.core.timeline.BringBackChoice
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.atTime
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.time.Instant

/** A photographed moment keeps its original offset, even if the device's zone has since changed. */
data class PlantLogMoment(val instant: Instant, val offset: UtcOffset = UtcOffset.ZERO) {
    internal fun wire(): String {
        val fixed = RecordStamp.text(instant, offset)
        val fraction = fixed.substring(20, 27).trimEnd('0')
        return fixed.take(19) + (if (fraction.isEmpty()) "" else "." + fraction) + fixed.substring(27)
    }
}

/** Metadata of a newly saved photo, after capture or selection. No bytes are needed. */
data class PlantLogPhoto(val id: String, val takenAt: PlantLogMoment)

/** Writes for a plant selected in one collection. The caller supplies its actual role, including for no-account mode. */
class PlantLogWrites(private val context: WriteContext, private val role: CollectionRole) {
    init { require(context.space.owner == RecordOwner.Collection) }

    fun addNote(
        plantIds: List<String>, text: String, occurredAt: PlantLogMoment? = null, comesBackOn: LocalDate? = null,
        picked: List<JsonObject> = emptyList(),
    ): List<RecordWrite> {
        val trimmed = DotNetText.trim(text)
        require(trimmed.isNotEmpty())
        require(comesBackOn == null || comesBackOn > context.now.toLocalDateTime(context.zone).date)
        permitNew("timeline", "Note")
        val ids = plantIds.map(::validId)
        return ids.map {
            timeline(it, "Note", trimmed, occurredAt ?: PlantLogMoment(context.now), emptyList(), comesBackOn = comesBackOn, picked = picked)
        }
    }

    /**
     * Adds the already-saved photos selected for this plant on their capture dates. With a note,
     * the newest photo dates the entire group. A helper's attachments must use Note, never Photo.
     * This overload does not reschedule photos or resolve mentions. Photos on a propagation follow
     * the same rules, with its id and [subjectType].
     */
    fun addPhotos(
        plantId: String, photos: List<PlantLogPhoto>, note: String? = null, asNotes: Boolean = false,
        subjectType: SubjectType = SubjectType.Plant,
    ): List<RecordWrite> {
        require(subjectType == SubjectType.Plant || subjectType == SubjectType.Propagation)
        val id = validId(plantId)
        val text = clean(note)
        val kind = if (text != null || asNotes || role == CollectionRole.Helper) "Note" else "Photo"
        permitNew("timeline", kind)
        photos.forEach { validId(it.id) }
        val groups = if (text == null) photos.groupBy { it.takenAt.instant.toLocalDateTime(context.zone).date }.values
                     else listOf(photos).filter(List<PlantLogPhoto>::isNotEmpty)
        return groups.map { group -> timeline(id, kind, text, group.maxBy { it.takenAt.instant }.takenAt, group.map { validId(it.id) }, subjectType) }
    }

    /** Logs a standalone manual moisture reading, not a replacement of an earlier reading on the round. */
    fun createReading(plantId: String, day: LocalDate, value: Int, notes: String?): RecordWrite.New {
        val id = validId(plantId)
        permitNew("careLogs", "MoistureReading")
        checkReading(day, value)
        val canonical = context.copy(createdBy = context.createdBy?.let(::validId), newId = { validId(context.newId()) })
        val row = (RoundWrites.reading(id, value, null, day, canonical) as RecordWrite.New).record
        val stamp = JsonPrimitive(PlantLogMoment(context.now).wire())
        return RecordWrite.New(row.edit(listOf(set("notes", JsonPrimitive(clean(notes))), set("updatedAt", stamp), set("createdAt", stamp))))
    }

    /** Changes only the date, number and note of a plain moisture reading; future fields stay untouched. */
    fun correctReading(plantId: String, stored: RawRecord, day: LocalDate, value: Int, notes: String?): RecordWrite.Edit {
        checkCare(plantId, stored)
        val data = stored.dataAsRead()
        val kind = (data["kind"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.let { DotNetEnum.parse(it, CareKind.entries, ignoreCase = true) }
        require(kind == CareKind.MoistureReading && !stored.set("deletedAt"))
        require(!stored.set("ownKindId") && !stored.set("feedName") && !stored.set("reservoirLevel") && !stored.set("waterLitres") &&
            !stored.set("ec") && !stored.set("ph") && !stored.set("harvestAmount") && !stored.set("harvestUnit") &&
            (data["products"] as? JsonArray).orEmpty().isEmpty())
        checkReading(day, value)
        fun change(name: String, value: JsonElement) = stored.data.setEdits(name, value)
        val edits = (change("occurredOn", JsonPrimitive(day.toString())) + change("moisture", JsonPrimitive(value)) +
            change("notes", JsonPrimitive(clean(notes))) + change("updatedAt", nextStamp(stored))).toMutableList()
        val created = timestamp(data["createdAt"]?.jsonPrimitive?.contentOrNull, context.zone)
        if (created == null || created == minStamp) {
            edits += change("createdAt", JsonPrimitive(PlantLogMoment(context.now).wire()))
            if (!stored.set("createdBy") && context.createdBy != null) edits += change("createdBy", JsonPrimitive(validId(context.createdBy)))
        }
        return RecordWrite.Edit(stored.key, edits)
    }

    /** Deleting a missing or previously deleted care row does not create another write. */
    fun deleteCare(plantId: String, stored: RawRecord?): List<RecordWrite> {
        require(role != CollectionRole.Viewer)
        if (stored == null) return emptyList()
        checkCare(plantId, stored)
        if (stored.set("deletedAt")) return emptyList()
        val stamp = nextStamp(stored)
        return listOf(RecordWrite.Edit(stored.key,
            stored.data.setEdits("updatedAt", stamp) + stored.data.setEdits("deletedAt", stamp)))
    }

    /**
     * TimelineService.CorrectAsync: changes the text and the day of a note or a photo and keeps the version it
     * replaces. Photos and measurements move to a new day with the entry. Empty when nothing changed. An entry of
     * measurements only changes its day. [stored] is a fresh read of the collection's photos and measurements.
     * [bringBack] is what the sheet says about a note's day to come back, and is saved in the same write. It keeps no
     * version, and null leaves the day as it is.
     */
    fun correctEntry(
        plantId: String, entry: RawRecord, text: String?, day: LocalDate, stored: List<RawRecord>,
        /** The entry has measurements after this, so a note without text or photos becomes an entry of them. */
        keepsMeasurements: Boolean = false,
        /** A propagation's entry is corrected the same way, and [plantId] is then the propagation. */
        subjectType: SubjectType = SubjectType.Plant,
        bringBack: BringBackChoice? = null,
        /** The mentions [text] was written with, when they aren't those that are stored. */
        mentions: List<JsonObject>? = null,
    ): List<RecordWrite> {
        val data = entry.dataAsRead()
        checkEntry(plantId, entry, subjectType)
        fun says(name: String, value: String) = data[name].string.equals(value, ignoreCase = true)
        val measured = data.isMeasuredEntry()
        require(!entry.set("deletedAt") && (measured || says("kind", "Note") || says("kind", "Photo")))
        val today = context.now.toLocalDateTime(context.zone).date
        require(day <= today)

        val photos = photosOf(data, stored)
        val old = data["text"].string
        val clean = if (measured) old else clean(text)
        val becomesMeasured = !measured && role == CollectionRole.Editor && clean == null && photos.isEmpty() && keepsMeasurements
        require(measured || clean != null || photos.isNotEmpty() || becomesMeasured)

        val happened = requireNotNull(timestamp(data["occurredAt"].string, context.zone))
        // The same day keeps the time it was recorded at
        val sameDay = happened.toLocalDateTime(context.zone).date == day
        val at = JsonPrimitive(momentOn(day, today).wire())
        val before = Mentions.stored(entry.data)
        val kept = if (measured) emptyList() else Mentions.keep(clean, mentions ?: before)
        val corrected = clean != old || !sameDay || kept != before
        // As TimelineService.SetComesBackAsync: only a note keeps a day, and only a new day must lie ahead
        val back = data["comesBackOn"].string
        // A correction without text makes it an entry of photos, but a note of photos that isn't corrected stays a note
        val stillNote = if (corrected) !measured && (clean != null || role != CollectionRole.Editor) else says("kind", "Note")
        val picked = if (stillNote) bringBack?.resolve(day, today) else null
        val next = if (bringBack == null || becomesMeasured) back else picked?.toString()
        if (!corrected && next == back) return emptyList()
        require(next == back || picked == null || picked > today)

        fun change(name: String, value: JsonElement) = entry.data.setEdits(name, value)
        val edits = change("updatedAt", nextStamp(entry)).toMutableList()
        if (!sameDay) edits += change("occurredAt", at)
        if (next != back) edits += change("comesBackOn", JsonPrimitive(next)) + change("cameBackDoneOn", JsonNull)
        if (!measured && corrected) {
            edits += change("text", JsonPrimitive(clean))
            if (becomesMeasured) {
                edits += change("kind", JsonPrimitive("Change")) + change("event", JsonPrimitive("Measured"))
                // Nothing is left to bring back
                edits += change("comesBackOn", JsonNull) + change("cameBackDoneOn", JsonNull)
            } else {
                // A helper may only save notes, also when only the photos are left
                edits += change("kind", JsonPrimitive(if (clean == null && role == CollectionRole.Editor) "Photo" else "Note"))
            }
            if (kept != before) edits += change("mentions", if (kept.isEmpty()) JsonNull else JsonArray(kept))
            edits += change("edits", JsonArray((data["edits"] as? JsonArray).orEmpty() + buildJsonObject {
                put("text", JsonPrimitive(old))
                put("occurredAt", data.getValue("occurredAt"))
                put("replacedAt", PlantLogMoment(context.now).wire())
            }))
        }
        val writes = mutableListOf(RecordWrite.Edit(entry.key, edits))
        if (!sameDay) {
            fun moved(row: RawRecord, field: String) =
                RecordWrite.Edit(row.key, row.data.setEdits(field, at) + row.data.setEdits("updatedAt", nextStamp(row)))
            writes += photos.map { moved(it, "takenAt") }
            writes += measurementsOf(entry, stored).map { moved(it, "measuredAt") }
        }
        return writes
    }

    /**
     * Deletes an entry with its photos and measurements, as the web's timeline does, and takes the photo off as the
     * plant's cover. [stored] is a fresh read of the collection's photos and measurements and the plant.
     */
    fun deleteEntry(plantId: String, entry: RawRecord?, stored: List<RawRecord>): List<RecordWrite> {
        require(role != CollectionRole.Viewer)
        if (entry == null) return emptyList()
        checkEntry(plantId, entry)
        if (entry.set("deletedAt")) return emptyList()
        val photos = photosOf(entry.dataAsRead(), stored)
        val plant = stored.firstOrNull { it.key.kind == "plants" && it.key.id == validId(plantId) }
        val cover = guid(plant?.data?.webField("coverPhotoId").string)
        return buildList {
            fun deleted(row: RawRecord): RecordWrite.Edit {
                val stamp = nextStamp(row)
                return RecordWrite.Edit(row.key, row.data.setEdits("updatedAt", stamp) + row.data.setEdits("deletedAt", stamp))
            }
            addAll(if (photos.isEmpty()) listOf(deleted(entry)) else deletedTogether((photos + entry).map(::deleted), context))
            addAll(measurementsOf(entry, stored).map(::deleted))
            // A plant without the photo shows the newest one, so a helper doesn't need to change it
            if (plant != null && role == CollectionRole.Editor && photos.any { it.key.id == cover }) {
                add(RecordWrite.Edit(plant.key, listOf(set("coverPhotoId", JsonNull), set("updatedAt", nextStamp(plant)))))
            }
        }
    }

    private fun checkEntry(plantId: String, entry: RawRecord, subjectType: SubjectType = SubjectType.Plant) {
        require(entry.key.space == context.space && entry.key.kind == "timeline")
        val data = entry.dataAsRead()
        require(guid(data["subjectId"].string) == validId(plantId) &&
            (data["subjectType"].string ?: "Plant").equals(subjectType.name, ignoreCase = true))
        require(HelperSync.maySend("timeline", entry.json, context.createdBy.orEmpty(), role))
    }

    /** Whether [entry] has photos that are still there, out of the photos in [stored]. */
    internal fun hasPhotos(entry: RawRecord, stored: List<RawRecord>) = photosOf(entry.dataAsRead(), stored).isNotEmpty()

    private fun photosOf(entry: JsonObject, stored: List<RawRecord>): List<RawRecord> {
        val ids = (entry["photoIds"] as? JsonArray).orEmpty().mapNotNull { guid(it.string) }
        val live = stored.filter { it.key.kind == "photos" && it.key.space == context.space && !it.set("deletedAt") &&
            HelperSync.maySend("photos", it.json, context.createdBy.orEmpty(), role) }.associateBy { it.key.id }
        return ids.distinct().mapNotNull(live::get)
    }

    private fun measurementsOf(entry: RawRecord, stored: List<RawRecord>) =
        // A helper can't save measurements
        if (role != CollectionRole.Editor) emptyList() else stored.filter {
            it.key.kind == "measurements" && it.key.space == context.space && !it.set("deletedAt") &&
                guid(it.data.webField("entryId").string) == entry.key.id
        }

    /** The time now for today, and noon for an earlier day, which has no time of day. */
    private fun momentOn(day: LocalDate, today: LocalDate): PlantLogMoment {
        val at = if (day == today) context.now else day.atTime(12, 0).toInstant(context.zone, TransitionHandler.USE_OFFSET_BEFORE)
        return PlantLogMoment(at, context.zone.offsetAt(at))
    }

    /** When to date a note written about [day]. */
    fun moment(day: LocalDate): PlantLogMoment = momentOn(day, context.now.toLocalDateTime(context.zone).date)

    private fun clean(text: String?) = text?.let(DotNetText::trim)?.takeIf(String::isNotEmpty)

    private val minStamp = Instant.parse("0001-01-01T00:00:00Z")
    private val offsetSuffix = Regex("([+-][0-9]{2}:[0-9]{2})$")

    private fun nextStamp(row: RawRecord): JsonPrimitive {
        val old = updatedToPass(row.data, now = context.now, zone = context.zone)
        val next = SyncRules.nextUpdatedAt(timestamp(old, context.zone) ?: minStamp, context.now)
        val offset = if (next > context.now && old != null) offsetSuffix.find(old)?.value?.let(UtcOffset::parse) else null
        return JsonPrimitive(PlantLogMoment(next, offset ?: UtcOffset.ZERO).wire())
    }

    private fun validId(value: String): String = requireNotNull(guid(value)) {
        "A record needs a plant or photo id."
    }.also { require(it != "00000000-0000-0000-0000-000000000000") }

    private fun RawRecord.set(field: String) = dataAsRead().webField(field).let { it != null && it != JsonNull }

    private fun checkCare(plantId: String, record: RawRecord) {
        require(record.key.space == context.space && record.key.kind == "careLogs")
        require(guid(record.dataAsRead()["plantId"]?.jsonPrimitive?.contentOrNull) == validId(plantId))
        require(HelperSync.maySend("careLogs", record.json, context.createdBy.orEmpty(), role))
    }

    private fun checkReading(day: LocalDate, value: Int) {
        require(day <= context.now.toLocalDateTime(context.zone).date && value in 0..10)
    }

    private fun permitNew(kind: String, subtype: String) {
        val body = buildJsonObject { put("createdBy", JsonPrimitive(context.createdBy)); put("kind", subtype) }
        require(HelperSync.maySend(kind, body.toString(), context.createdBy.orEmpty(), role))
    }

    private fun set(name: String, value: JsonElement) = JsonEdit.Set(listOf(JsonStep.Field(name)), value)

    private fun timeline(
        subjectId: String, kind: String, text: String?, at: PlantLogMoment, photos: List<String>,
        subjectType: SubjectType = SubjectType.Plant, comesBackOn: LocalDate? = null, picked: List<JsonObject> = emptyList(),
    ): RecordWrite.New {
        val stamp = PlantLogMoment(context.now).wire()
        val body = buildJsonObject {
            put("createdBy", JsonPrimitive(context.createdBy?.let(::validId))); put("subjectType", subjectType.name); put("subjectId", subjectId)
            put("occurredAt", at.wire()); put("kind", kind); put("text", JsonPrimitive(text))
            for (key in listOf("lines", "event", "failReason", "count", "price")) put(key, JsonNull)
            put("photoIds", JsonArray(photos.map(::JsonPrimitive)))
            for (key in listOf("relatedType","relatedId","pestCaseId","pestTreatmentId","comesBackOn","cameBackDoneOn"))
                put(key, JsonNull)
            put("mentions", Mentions.wire(text, picked))
            if (comesBackOn != null) put("comesBackOn", comesBackOn.toString())
            put("edits", JsonArray(emptyList())); put("id", validId(context.newId()))
            put("createdAt", stamp); put("updatedAt", stamp); put("deletedAt", JsonNull)
        }
        return RecordWrite.New(RawRecord.read(context.space, "timeline", body.toString()))
    }
}

internal fun JsonObject.isMeasuredEntry() = this["kind"].string?.trim().equals("Change", ignoreCase = true) &&
    this["event"].string?.trim().equals("Measured", ignoreCase = true)
