package app.stikling.core.care

import app.stikling.core.model.CareScope
import app.stikling.core.model.DotNetText
import app.stikling.core.model.EMPTY_ID
import app.stikling.core.model.IntervalUnit
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.guid
import app.stikling.core.sync.hasValue
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.offsetAt
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Instant

/** Validation errors from CareInterval.Validate, in the same order. */
enum class CareIntervalProblem {
    NotWatering,
    FeedOnly,
    EveryAtLeastOne,
    BothMonths,
    MonthRange,
    SemiHydroEverywhere,
    PickRoom,
    PickTag,
    PickPlant,
}

/** The editable fields of a care interval, as edited on CareIntervalEdit.razor. */
data class CareIntervalInput(
    val kind: CareKind = CareKind.Fertilised,
    val ownKindId: String? = null,
    val feedId: String? = null,
    val every: Int = 2,
    val unit: IntervalUnit = IntervalUnit.Weeks,
    val fromMonth: Int? = null,
    val toMonth: Int? = null,
    val scope: CareScope = CareScope.Everywhere,
    val onlySemiHydro: Boolean = false,
    val placeId: String? = null,
    val tag: String? = null,
    val plantIds: List<String> = emptyList(),
    val notes: String? = null,
)

/**
 * Pure write rules for creating, editing and deleting a care interval, matching CareInterval.cs
 * and CareIntervalEdit.razor. Only editors may change care intervals.
 */
object CareIntervalWrites {
    val allowedKinds: List<CareKind> = listOf(
        CareKind.Fertilised,
        CareKind.Flushed,
        CareKind.Repotted,
        CareKind.Pruned,
        CareKind.Rotated,
        CareKind.LeavesCleaned,
        CareKind.Harvested,
    )

    /** Matches PlantTags.Clean: splits on ASCII space, trims each piece with .NET whitespace, drops blanks. */
    fun cleanTag(tag: String?): String? {
        if (tag == null || DotNetText.trim(tag).isEmpty()) return null
        return tag.split(' ')
            .map(DotNetText::trim)
            .filter(String::isNotEmpty)
            .joinToString(" ")
            .ifEmpty { null }
    }

    /** Matches Format.Clean: trims .NET whitespace and turns blank text into null. */
    fun cleanNotes(notes: String?): String? = notes?.let(DotNetText::trim)?.ifEmpty { null }

    /** Applies the form's cleaning before Validate runs. */
    fun clean(input: CareIntervalInput): CareIntervalInput = input.copy(
        feedId = if (input.kind == CareKind.Fertilised) input.feedId else null,
        placeId = if (input.scope == CareScope.Room) input.placeId else null,
        tag = if (input.scope == CareScope.Tag) cleanTag(input.tag) else null,
        plantIds = if (input.scope == CareScope.PickedPlants) input.plantIds.distinct() else emptyList(),
        notes = cleanNotes(input.notes),
    )

    /** Matches CareInterval.Validate on [input] as given, without cleaning it first. */
    fun validate(input: CareIntervalInput): List<CareIntervalProblem> = buildList {
        if (input.ownKindId == null) {
            if (input.kind !in allowedKinds) add(CareIntervalProblem.NotWatering)
        } else if (input.kind != CareKind.Fertilised && input.kind != CareKind.Rotated) {
            add(CareIntervalProblem.NotWatering)
        }
        if (input.feedId != null && input.kind != CareKind.Fertilised) add(CareIntervalProblem.FeedOnly)
        if (input.every < 1) add(CareIntervalProblem.EveryAtLeastOne)
        if ((input.fromMonth == null) != (input.toMonth == null)) {
            add(CareIntervalProblem.BothMonths)
        } else if ((input.fromMonth != null && input.fromMonth !in 1..12) || (input.toMonth != null && input.toMonth !in 1..12)) {
            add(CareIntervalProblem.MonthRange)
        }
        if (input.onlySemiHydro && input.scope != CareScope.Everywhere) add(CareIntervalProblem.SemiHydroEverywhere)
        if (input.scope == CareScope.Room && input.placeId == null) add(CareIntervalProblem.PickRoom)
        if (input.scope == CareScope.Tag && cleanTag(input.tag) == null) add(CareIntervalProblem.PickTag)
        if (input.scope == CareScope.PickedPlants && input.plantIds.isEmpty()) add(CareIntervalProblem.PickPlant)
    }

    /** True when [ownKindId] refers to a live own kind of care that counts as watering. */
    fun countsAsWatering(ownKindId: String?, ownKinds: List<RawRecord>): Boolean {
        val target = guid(ownKindId) ?: return false
        return ownKinds.any { record ->
            record.key.kind == RecordKinds.ownCareKinds.name &&
                record.key.id == target &&
                !record.data.hasValue("deletedAt") &&
                record.data["countsAs"].string.equals(CareKind.Watered.name, ignoreCase = true)
        }
    }

    /** Creates a new care interval with every field in the order System.Text.Json writes CareInterval. */
    fun create(
        input: CareIntervalInput,
        context: WriteContext,
        role: CollectionRole,
        ownKinds: List<RawRecord> = emptyList(),
        startsOn: LocalDate? = null,
    ): RecordWrite.New {
        permit(context, role, ownKinds)
        val cleaned = normalizeIds(clean(input))
        require(!countsAsWatering(cleaned.ownKindId, ownKinds)) { "An own kind that counts as watering cannot be an interval." }
        require(validate(cleaned).isEmpty()) { "The care interval is not valid." }
        val id = validId(context.newId())
        val stamp = wireStamp(context.now)
        val start = startsOn ?: context.now.toLocalDateTime(context.zone).date
        val body = buildJsonObject {
            put("kind", cleaned.kind.name)
            put("ownKindId", str(cleaned.ownKindId))
            put("feedId", str(cleaned.feedId))
            put("every", cleaned.every)
            put("unit", cleaned.unit.name)
            put("fromMonth", num(cleaned.fromMonth))
            put("toMonth", num(cleaned.toMonth))
            put("scope", cleaned.scope.name)
            put("onlySemiHydro", cleaned.onlySemiHydro)
            put("placeId", str(cleaned.placeId))
            put("tag", str(cleaned.tag))
            put("plantIds", JsonArray(cleaned.plantIds.map(::JsonPrimitive)))
            put("startsOn", start.toString())
            put("notes", str(cleaned.notes))
            put("id", id)
            put("createdAt", stamp)
            put("updatedAt", stamp)
            put("deletedAt", JsonNull)
        }
        return RecordWrite.New(RawRecord.read(context.space, RecordKinds.careIntervals.name, body.toString()))
    }

    /** Edits a live care interval, changing only the editable fields and updatedAt so unknown fields stay. */
    fun edit(
        existing: RawRecord,
        input: CareIntervalInput,
        context: WriteContext,
        role: CollectionRole,
        ownKinds: List<RawRecord> = emptyList(),
    ): RecordWrite.Edit {
        permit(context, role, ownKinds)
        require(existing.key.space == context.space && existing.key.kind == RecordKinds.careIntervals.name) {
            "The record is not a care interval in this collection."
        }
        val data = existing.data
        require(!data.hasValue("deletedAt")) { "A deleted care interval cannot be edited." }
        require(!countsAsWatering(guid(data["ownKindId"].string), ownKinds)) {
            "An interval turned off by a watering kind can only be deleted."
        }
        val cleaned = normalizeIds(clean(input))
        require(!countsAsWatering(cleaned.ownKindId, ownKinds)) { "An own kind that counts as watering cannot be an interval." }
        require(validate(cleaned).isEmpty()) { "The care interval is not valid." }
        val edits = mutableListOf(
            set("kind", JsonPrimitive(cleaned.kind.name)),
            set("ownKindId", str(cleaned.ownKindId)),
            set("feedId", str(cleaned.feedId)),
            set("every", JsonPrimitive(cleaned.every)),
            set("unit", JsonPrimitive(cleaned.unit.name)),
            set("fromMonth", num(cleaned.fromMonth)),
            set("toMonth", num(cleaned.toMonth)),
            set("scope", JsonPrimitive(cleaned.scope.name)),
            set("onlySemiHydro", JsonPrimitive(cleaned.onlySemiHydro)),
            set("placeId", str(cleaned.placeId)),
            set("tag", str(cleaned.tag)),
            set("plantIds", JsonArray(cleaned.plantIds.map(::JsonPrimitive))),
            set("notes", str(cleaned.notes)),
        )
        if ((timestamp(data["createdAt"].string, context.zone) ?: MIN_INSTANT) == MIN_INSTANT) {
            edits += set("createdAt", JsonPrimitive(wireStamp(context.now)))
        }
        edits += set("updatedAt", JsonPrimitive(nextStamp(data, context)))
        return RecordWrite.Edit(existing.key, edits)
    }

    /** Soft deletes a care interval. An already-deleted interval produces no writes. */
    fun delete(existing: RawRecord, context: WriteContext, role: CollectionRole): List<RecordWrite> {
        require(role == CollectionRole.Editor && context.space.owner == RecordOwner.Collection) {
            "Only an editor can delete a care interval."
        }
        require(existing.key.space == context.space && existing.key.kind == RecordKinds.careIntervals.name) {
            "The record is not a care interval in this collection."
        }
        if (existing.data.hasValue("deletedAt")) return emptyList()
        val next = JsonPrimitive(nextStamp(existing.data, context))
        return listOf(RecordWrite.Edit(existing.key, listOf(set("updatedAt", next), set("deletedAt", next))))
    }

    private fun permit(context: WriteContext, role: CollectionRole, ownKinds: List<RawRecord>) {
        require(role == CollectionRole.Editor && context.space.owner == RecordOwner.Collection) {
            "Only an editor can change a care interval."
        }
        require(ownKinds.all { it.key.space == context.space }) {
            "Own care kinds must belong to the open collection."
        }
    }

    private fun normalizeIds(input: CareIntervalInput): CareIntervalInput = input.copy(
        ownKindId = input.ownKindId?.let(::validId),
        feedId = input.feedId?.let(::validId),
        placeId = input.placeId?.let(::validId),
        plantIds = input.plantIds.map(::validId).distinct(),
    )

    private fun validId(value: String): String =
        requireNotNull(guid(value)) { "A GUID is required." }.also {
            require(it != EMPTY_ID) { "An empty GUID is not allowed." }
        }

    private fun str(value: String?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull
    private fun num(value: Int?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull
    private fun set(field: String, value: JsonElement) = JsonEdit.Set(listOf(JsonStep.Field(field)), value)

    private fun wireStamp(at: Instant, offset: UtcOffset = UtcOffset.ZERO): String {
        val full = RecordStamp.text(at, offset)
        val dot = full.indexOf('.')
        val frac = full.substring(dot + 1, dot + 8).trimEnd('0')
        return full.take(dot) + (if (frac.isEmpty()) "" else "." + frac) + full.substring(dot + 8)
    }

    private fun nextStamp(data: JsonObject, context: WriteContext): String {
        val oldText = data["updatedAt"].string
        val old = timestamp(oldText, context.zone) ?: MIN_INSTANT
        val next = SyncRules.nextUpdatedAt(old, context.now)
        val clock = Instant.fromEpochSeconds(context.now.epochSeconds, context.now.nanosecondsOfSecond / 100 * 100)
        if (next <= clock || oldText == null) return wireStamp(next)
        val tail = oldText.substringAfter('T', "")
        val offsetStart = tail.indexOfFirst { it == '+' || it == '-' }
        val offset = when {
            tail.endsWith("Z") -> UtcOffset.ZERO
            offsetStart >= 0 -> tail.substring(offsetStart).let { UtcOffset.parse(if (it.length == 3) "$it:00" else it) }
            else -> context.zone.offsetAt(old)
        }
        return wireStamp(next, offset)
    }
}
