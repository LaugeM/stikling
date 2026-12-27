package app.stikling.core.care

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.FormEdits
import app.stikling.core.measurements.edit
import app.stikling.core.measurements.id
import app.stikling.core.measurements.idAt
import app.stikling.core.measurements.live
import app.stikling.core.measurements.makeRecord
import app.stikling.core.measurements.remove
import app.stikling.core.storage.webField
import app.stikling.core.model.CareScope
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.IntervalUnit
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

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
@Serializable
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

    private val edits = FormEdits(
        CareIntervalInput.serializer(),
        listOf("kind", "ownKindId", "feedId"),
        listOf("every", "unit"),
        listOf("fromMonth", "toMonth"),
        listOf("scope", "onlySemiHydro", "placeId", "tag", "plantIds"),
    )

    /**
     * What to save when the interval may have been changed somewhere else since the form read [opened]. [newer] is how it is
     * stored now. Throws AskFirst when the person has to choose first. See [FormEdits].
     */
    fun merge(opened: CareIntervalInput, mine: CareIntervalInput, newer: CareIntervalInput, answers: EditAnswers): CareIntervalInput {
        if (newer == opened) return mine
        // The order of the picked plants means nothing, so another order isn't a change
        fun CareIntervalInput.like(other: CareIntervalInput) =
            if (plantIds.toSet() == other.plantIds.toSet()) copy(plantIds = other.plantIds) else this
        return edits.merge(opened, mine.like(newer).like(opened), newer.like(opened), answers) { validate(clean(it)) }
    }

    /** True when [ownKindId] refers to a live own kind of care that counts as watering. */
    fun countsAsWatering(ownKindId: String?, ownKinds: List<RawRecord>): Boolean {
        val target = guid(ownKindId) ?: return false
        return ownKinds.any { record ->
            val countsAs = (record.data.webField("countsAs") as? JsonPrimitive)?.takeUnless { it == JsonNull }?.content
            record.key.kind == RecordKinds.ownCareKinds.name &&
                record.key.id == target &&
                (record.data.webField("deletedAt") ?: JsonNull) == JsonNull &&
                countsAs != null && DotNetEnum.parse(countsAs, CareKind.entries, ignoreCase = true) == CareKind.Watered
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
        val start = startsOn ?: context.now.toLocalDateTime(context.zone).date
        return makeRecord(RecordKinds.careIntervals.name, {
            for ((name, value) in fields(cleaned)) {
                if (name == "notes") put("startsOn", start.toString())
                put(name, value)
            }
        }, context.newId(), context)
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
        requireInterval(existing, context)
        require(existing.live(context)) { "A deleted care interval cannot be edited." }
        require(!countsAsWatering(existing.data.idAt("ownKindId"), ownKinds)) {
            "An interval turned off by a watering kind can only be deleted."
        }
        val cleaned = normalizeIds(clean(input))
        require(!countsAsWatering(cleaned.ownKindId, ownKinds)) { "An own kind that counts as watering cannot be an interval." }
        require(validate(cleaned).isEmpty()) { "The care interval is not valid." }
        return edit(existing, JsonObject(fields(cleaned)), context)
    }

    /** Soft deletes a care interval. An already-deleted interval produces no writes. */
    fun delete(existing: RawRecord, context: WriteContext, role: CollectionRole): List<RecordWrite> {
        permit(context, role)
        requireInterval(existing, context)
        return if (existing.live(context)) listOf(remove(existing, context)) else emptyList()
    }

    /** The fields the form sets, in the order CareInterval declares them. */
    private fun fields(input: CareIntervalInput): Map<String, JsonElement> = linkedMapOf(
        "kind" to JsonPrimitive(input.kind.name),
        "ownKindId" to str(input.ownKindId),
        "feedId" to str(input.feedId),
        "every" to JsonPrimitive(input.every),
        "unit" to JsonPrimitive(input.unit.name),
        "fromMonth" to num(input.fromMonth),
        "toMonth" to num(input.toMonth),
        "scope" to JsonPrimitive(input.scope.name),
        "onlySemiHydro" to JsonPrimitive(input.onlySemiHydro),
        "placeId" to str(input.placeId),
        "tag" to str(input.tag),
        "plantIds" to JsonArray(input.plantIds.map(::JsonPrimitive)),
        "notes" to str(input.notes),
    )

    private fun permit(context: WriteContext, role: CollectionRole, ownKinds: List<RawRecord> = emptyList()) {
        require(role == CollectionRole.Editor && context.space.owner == RecordOwner.Collection) {
            "Only an editor can change a care interval."
        }
        require(ownKinds.all { it.key.space == context.space }) {
            "Own care kinds must belong to the open collection."
        }
    }

    private fun requireInterval(existing: RawRecord, context: WriteContext) =
        require(existing.key.space == context.space && existing.key.kind == RecordKinds.careIntervals.name) {
            "The record is not a care interval in this collection."
        }

    private fun normalizeIds(input: CareIntervalInput): CareIntervalInput = input.copy(
        ownKindId = input.ownKindId?.let(::id),
        feedId = input.feedId?.let(::id),
        placeId = input.placeId?.let(::id),
        plantIds = input.plantIds.map(::id).distinct(),
    )

    private fun str(value: String?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull
    private fun num(value: Int?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull
}
