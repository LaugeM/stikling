package app.stikling.core.today

import app.stikling.core.care.SubjectType
import app.stikling.core.model.DotNetText
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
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

    fun addNote(plantIds: List<String>, text: String, occurredAt: PlantLogMoment? = null): List<RecordWrite> {
        val trimmed = DotNetText.trim(text)
        require(trimmed.isNotEmpty())
        permitNew("timeline", "Note")
        val ids = plantIds.map(::validId)
        return ids.map { timeline(it, "Note", trimmed, occurredAt ?: PlantLogMoment(context.now), emptyList()) }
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
        require(stored.data["kind"] == JsonPrimitive("MoistureReading") && !stored.set("deletedAt"))
        require(!stored.set("ownKindId") && !stored.set("feedName") && !stored.set("reservoirLevel") && !stored.set("waterLitres") &&
            !stored.set("ec") && !stored.set("ph") && !stored.set("harvestAmount") && !stored.set("harvestUnit") &&
            (stored.data["products"] as? JsonArray).orEmpty().isEmpty())
        checkReading(day, value)
        val edits = mutableListOf(set("occurredOn", JsonPrimitive(day.toString())),
            set("moisture", JsonPrimitive(value)), set("notes", JsonPrimitive(clean(notes))),
            set("updatedAt", nextStamp(stored)))
        val created = timestamp(stored.data["createdAt"]?.jsonPrimitive?.contentOrNull, TimeZone.UTC)
        if (created == null || created == minStamp) {
            edits += set("createdAt", JsonPrimitive(PlantLogMoment(context.now).wire()))
            if (!stored.set("createdBy") && context.createdBy != null) edits += set("createdBy", JsonPrimitive(validId(context.createdBy)))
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
        return listOf(RecordWrite.Edit(stored.key, listOf(set("updatedAt", stamp), set("deletedAt", stamp))))
    }

    private fun clean(text: String?) = text?.let(DotNetText::trim)?.takeIf(String::isNotEmpty)

    private val minStamp = Instant.parse("0001-01-01T00:00:00Z")
    private val offsetSuffix = Regex("([+-][0-9]{2}:[0-9]{2})$")

    private fun nextStamp(row: RawRecord): JsonPrimitive {
        val old = row.data["updatedAt"]?.jsonPrimitive?.contentOrNull
        val next = SyncRules.nextUpdatedAt(timestamp(old, TimeZone.UTC) ?: minStamp, context.now)
        val offset = if (next > context.now && old != null) offsetSuffix.find(old)?.value?.let(UtcOffset::parse) else null
        return JsonPrimitive(PlantLogMoment(next, offset ?: UtcOffset.ZERO).wire())
    }

    private fun validId(value: String): String = requireNotNull(guid(value)) {
        "A record needs a plant or photo id."
    }.also { require(it != "00000000-0000-0000-0000-000000000000") }

    private fun RawRecord.set(field: String) = data[field].let { it != null && it != JsonNull }

    private fun checkCare(plantId: String, record: RawRecord) {
        require(record.key.space == context.space && record.key.kind == "careLogs")
        require(guid(record.data["plantId"]?.jsonPrimitive?.contentOrNull) == validId(plantId))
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
        subjectType: SubjectType = SubjectType.Plant,
    ): RecordWrite.New {
        val stamp = PlantLogMoment(context.now).wire()
        val body = buildJsonObject {
            put("createdBy", JsonPrimitive(context.createdBy?.let(::validId))); put("subjectType", subjectType.name); put("subjectId", subjectId)
            put("occurredAt", at.wire()); put("kind", kind); put("text", JsonPrimitive(text))
            for (key in listOf("lines", "event", "failReason", "count", "price")) put(key, JsonNull)
            put("photoIds", JsonArray(photos.map(::JsonPrimitive)))
            for (key in listOf("relatedType","relatedId","pestCaseId","pestTreatmentId","comesBackOn","cameBackDoneOn","mentions"))
                put(key, JsonNull)
            put("edits", JsonArray(emptyList())); put("id", validId(context.newId()))
            put("createdAt", stamp); put("updatedAt", stamp); put("deletedAt", JsonNull)
        }
        return RecordWrite.New(RawRecord.read(context.space, "timeline", body.toString()))
    }
}
