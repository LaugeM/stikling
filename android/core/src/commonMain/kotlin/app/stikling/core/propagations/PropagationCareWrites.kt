package app.stikling.core.propagations

import app.stikling.core.care.FeedWithWatering
import app.stikling.core.model.*
import app.stikling.core.plantform.updatedPast
import app.stikling.core.plantform.formStamp
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.RoundWrites
import app.stikling.core.today.WriteContext
import app.stikling.core.today.careDose
import app.stikling.core.today.cleanCareText
import app.stikling.core.today.validDose
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

/** The Care sheet on a propagation. Ports `PropagationCareService` and the sheet's own choices. */
object PropagationCareWrites {
    /** Water only has its water to change. Everything else is watered, with a meter reading if there is a meter. */
    fun kindsFor(medium: GrowingMedium): List<PropagationCareKind> = when (medium) {
        GrowingMedium.Water, GrowingMedium.CormRiser -> listOf(PropagationCareKind.ChangedWater)
        else -> listOf(PropagationCareKind.Watered, PropagationCareKind.MoistureReading)
    }

    fun takesFeed(kind: PropagationCareKind) =
        kind == PropagationCareKind.Watered || kind == PropagationCareKind.ChangedWater

    /**
     * One care entry, as the web's sheet saves it. The feed goes only with a watering or a water change,
     * and the entry keeps its own copy of the doses. [products] are the stored product records.
     */
    fun log(
        batch: RawRecord, kind: PropagationCareKind, day: LocalDate, moisture: Int?, feed: RawRecord?,
        products: List<RawRecord>, role: CollectionRole, context: WriteContext,
    ): RecordWrite.New {
        require(context.space.owner == RecordOwner.Collection)
        require(batch.key.space == context.space && batch.key.kind == RecordKinds.propagations.name)
        require(role == CollectionRole.Editor || role == CollectionRole.Helper && context.createdBy != null)
        val data = batch.data.asBatchRead()
        require(!data.batchPresent("deletedAt")) { "The propagation is deleted." }
        val stage = data.value("stage", PropagationStage.Started)
        require(stage != PropagationStage.Done && stage != PropagationStage.Failed) { "The propagation is finished." }
        val today = context.now.toLocalDateTime(context.zone).date
        val started = data.day("startedOn") ?: MIN_DAY
        require(day in started..today) { "Care is between the start day and today." }
        if (kind == PropagationCareKind.MoistureReading) require(moisture != null && moisture in 0..10)
        else require(moisture == null)

        val fed = feed?.takeIf { takesFeed(kind) }
        var doses = emptyList<JsonObject>()
        var name: String? = null
        var feedId: String? = null
        if (fed != null) {
            require(fed.key.space == context.space && fed.key.kind == RecordKinds.feeds.name)
            val stored = requireNotNull(RecordReader(context.zone).decode<Feed>(fed.data))
            require(!stored.isDeleted && !fed.data.batchPresent("deletedAt"))
            doses = FeedWithWatering.doses(stored, products).map { careDose(it) }
            require(doses.all(::validDose))
            name = cleanCareText(stored.name)
            feedId = guid(fed.key.id)
        }

        val stamp = formStamp(context.now)
        val entry = buildJsonObject {
            put("createdBy", context.createdBy?.let(::JsonPrimitive) ?: JsonNull)
            put("propagationId", batch.key.id)
            put("occurredOn", day.toString())
            put("kind", kind.name)
            put("moisture", JsonPrimitive(moisture))
            put("notes", JsonNull)
            put("products", JsonArray(doses))
            put("feedId", JsonPrimitive(feedId))
            put("feedName", JsonPrimitive(name))
            put("waterLitres", JsonNull)
            put("id", context.newId())
            put("createdAt", stamp)
            put("updatedAt", stamp)
            put("deletedAt", JsonNull)
        }
        return RecordWrite.New(RawRecord.read(context.space, RecordKinds.propagationCareLogs.name, entry.toString()))
    }

    /** PropagationCareService.CorrectReadingAsync: a meter button corrects only the live reading it showed. */
    fun correctReading(entry: RawRecord, batchId: String, value: Int, role: CollectionRole, context: WriteContext): RecordWrite.Edit {
        require(value in 0..10 && entry.key.space == context.space && entry.key.kind == RecordKinds.propagationCareLogs.name)
        val read = requireNotNull(RecordReader(context.zone).decode<PropagationCareLog>(entry.data))
        require(!read.isDeleted && read.propagationId == batchId && read.kind == PropagationCareKind.MoistureReading)
        require(mayRemove(entry.data.webField("createdBy").string, role, context.createdBy))
        return RecordWrite.Edit(entry.key, entry.data.setEdits("moisture", JsonPrimitive(value)) +
            entry.data.setEdits("updatedAt", JsonPrimitive(updatedPast(entry.data, context))))
    }

    /** Remove in the sheet's history. A helper can only take away what they added. Empty when it's already gone. */
    fun delete(entry: RawRecord, role: CollectionRole, context: WriteContext): List<RecordWrite> {
        require(entry.key.space == context.space && entry.key.kind == RecordKinds.propagationCareLogs.name)
        if (entry.data.batchPresent("deletedAt")) return emptyList()
        require(mayRemove(entry.data.webField("createdBy").string, role, context.createdBy))
        return RoundWrites.delete(entry, context)
    }

    /** `MemberAccess.CanChangeEntry`: an editor, or a helper with their own entry. */
    fun mayRemove(createdBy: String?, role: CollectionRole, personId: String?): Boolean =
        role == CollectionRole.Editor ||
            role == CollectionRole.Helper && guid(createdBy) != null && guid(createdBy) == guid(personId)
}
