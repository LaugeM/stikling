package app.stikling.core.care

import app.stikling.core.model.EMPTY_ID
import app.stikling.core.model.Feed
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.hasValue
import app.stikling.core.sync.string
import app.stikling.core.today.IntervalGroup
import app.stikling.core.today.PlantCareEntry
import app.stikling.core.today.PlantCareWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.toLocalDateTime

/** The writes produced by logging a due care interval group, and the new care log ids for undo. */
data class CareIntervalLogResult(val entryIds: List<String>, val writes: List<RecordWrite>)

/**
 * Pure write rules for logging a due care interval group on Today and undoing it,
 * porting CareIntervalService.LogAsync and CareIntervalService.UndoAsync through PlantCareWrites.
 */
object CareIntervalLogWrites {
    fun log(
        group: IntervalGroup,
        plantIds: List<String>,
        stored: List<RawRecord>,
        context: WriteContext,
        role: CollectionRole,
    ): CareIntervalLogResult = log(group.kind, group.ownKindId, group.feedId, plantIds, stored, context, role)

    fun log(
        kind: CareKind,
        ownKindId: String?,
        feedId: String?,
        plantIds: List<String>,
        stored: List<RawRecord>,
        context: WriteContext,
        role: CollectionRole,
    ): CareIntervalLogResult {
        permit(stored, context, role)
        val ids = plantIds.map(::validId).distinct()
        if (ids.isEmpty()) return CareIntervalLogResult(emptyList(), emptyList())

        val reader = RecordReader(context.zone)
        val liveFeeds = stored
            .filter { it.key.kind == RecordKinds.feeds.name && !it.data.hasValue("deletedAt") }
            .associateBy { it.key.id }
        val products = stored.filter { it.key.kind == RecordKinds.products.name }
        val feed = feedId?.let(::guid)?.let(liveFeeds::get)?.let { reader.decode<Feed>(it.data) }
        val doses = if (feed != null) FeedWithWatering.doses(feed, products) else emptyList()

        val ownName = ownKindId?.let(::guid)?.let { ownId ->
            stored.firstOrNull {
                it.key.kind == RecordKinds.ownCareKinds.name &&
                    it.key.id == ownId &&
                    !it.data.hasValue("deletedAt")
            }?.data?.get("name").string
        }

        val today = context.now.toLocalDateTime(context.zone).date
        val entry = PlantCareEntry(
            occurredOn = today,
            kind = kind,
            products = doses,
            feedId = feed?.id,
            feedName = feed?.name,
            ownKindId = ownKindId?.let(::validId),
            ownKindName = ownName,
        )
        val batch = PlantCareWrites(context, role, stored).logMany(ids, entry)
        val createdIds = batch.writes
            .filterIsInstance<RecordWrite.New>()
            .filter { it.record.key.kind == RecordKinds.careLogs.name }
            .map { it.record.key.id }
        return CareIntervalLogResult(createdIds, batch.writes)
    }

    /** Takes back what [log] wrote, soft-deleting each live care entry. */
    fun undo(
        entryIds: List<String>,
        stored: List<RawRecord>,
        context: WriteContext,
        role: CollectionRole,
    ): List<RecordWrite> {
        permit(stored, context, role)
        val ids = entryIds.map(::validId).distinct()
        if (ids.isEmpty()) return emptyList()
        val writer = PlantCareWrites(context, role, stored)
        return ids.flatMap { writer.delete(it) }
    }

    private fun permit(stored: List<RawRecord>, context: WriteContext, role: CollectionRole) {
        require(context.space.owner == RecordOwner.Collection && stored.all { it.key.space == context.space }) {
            "Records must belong to the open collection."
        }
        val person = context.createdBy?.let(::guid)?.takeIf { it != EMPTY_ID }
        require(role == CollectionRole.Editor || (role == CollectionRole.Helper && person != null)) {
            "This role cannot log care."
        }
    }

    private fun validId(value: String): String =
        requireNotNull(guid(value)) { "A GUID is required." }.also {
            require(it != EMPTY_ID) { "An empty GUID is not allowed." }
        }
}
