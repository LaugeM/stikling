package app.stikling.core.propagations

import app.stikling.core.model.LooseDate
import app.stikling.core.plantform.MarkChanges
import app.stikling.core.plantform.PlantFlag
import app.stikling.core.plantform.PlantVerdict
import app.stikling.core.plantform.StoredFlag
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.ExampleFamily
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject

/**
 * One thing done with a propagation from the menu on its page. Where a sheet showed what it had, the action brings that
 * along, so only what the person changed is written over what is stored by then.
 */
sealed interface BatchAction {
    /** [was] is the day the sheet showed it as dormant since. */
    data class Rest(val since: LocalDate, val was: LocalDate? = null) : BatchAction
    data object WakeUp : BatchAction
    data class Verdict(val was: PlantVerdict, val now: PlantVerdict) : BatchAction
    /** Changes the flag that was raised on [since], or raises one when [was] is null. */
    data class Flag(val was: PlantFlag?, val now: PlantFlag, val since: LocalDate? = null) : BatchAction
    /** Takes away the flag that was raised on [since] and said [reason]. */
    data class ClearFlag(val since: LocalDate?, val reason: String) : BatchAction
    /** [was] is how many were offered when the sheet opened. */
    data class Spares(val was: Int, val count: Int) : BatchAction
    data class Hide(val on: Boolean) : BatchAction
    data object Delete : BatchAction
}

/** How a propagation stands now, for the marks and the menu on its page. */
class BatchStanding private constructor(val data: BatchEndSheetData, private val raised: StoredFlag) {
    val flag get() = raised.flag
    val flagSince get() = raised.since
    val verdict = PlantVerdict(data.verdict?.name, data.verdictReason, data.verdictRating)
    val isActive get() = data.batch.isActive

    /** `PublicCollectionPage.CouldShowPropagation` */
    val canBePublic get() = isActive && !ExampleFamily.isExample(data.batch.id)

    /** The month or the day the flag waits for, or null when it counts already. */
    fun waitsFor(today: LocalDate): String? = raised.waitsFor(today)

    companion object {
        /** Null when it is deleted. Throws when this version can't read it well enough to change it. */
        internal fun read(raw: JsonObject, role: CollectionRole, today: LocalDate, nextRound: LocalDate?, zone: TimeZone): BatchStanding? =
            BatchEndSheetLoader.read(raw, role, today, nextRound, zone)?.let { BatchStanding(it, StoredFlag(outcomeView(raw))) }
    }
}

/** Turns an action into its writes, from the propagation as it is now. A refusal is an [IllegalArgumentException]. */
object BatchActionPlan {
    /**
     * What to save, in order and in one go. Empty when it is that way already, and null when the propagation isn't as it
     * was when the person chose this. [row] is one that isn't deleted.
     */
    fun plan(action: BatchAction, row: RawRecord, role: CollectionRole, ctx: WriteContext): List<RecordWrite>? {
        require(role == CollectionRole.Editor) { "role" }
        val today = ctx.now.toLocalDateTime(ctx.zone).date
        val now = requireNotNull(BatchStanding.read(row.data, role, today, null, ctx.zone)) { "deleted" }
        // These two work on a finished one too
        if (!now.isActive && action !is BatchAction.Verdict && action != BatchAction.Delete) return null
        val writer = PropagationOutcomes(ctx, role)
        fun save(change: BatchEndChange) = now.data.writes(change, row, writer)

        return when (action) {
            is BatchAction.Rest -> {
                require(now.data.dormancyDateFits(action.since)) { "since" }
                if (!MarkChanges.rests(action.was, action.since, now.data.batch.dormantSince)) null else save(BatchEndChange.Rest(action.since))
            }
            BatchAction.WakeUp -> save(BatchEndChange.Rest(null))
            is BatchAction.Verdict -> MarkChanges.verdict(action.was, action.now, now.verdict)?.let {
                save(BatchEndChange.Verdict(it.verdict?.let(BatchVerdict::valueOf), it.reason, it.rating))
            }
            is BatchAction.Flag -> MarkChanges.flag(action.was, action.now, action.since, StoredFlag(outcomeView(row.data)), today)?.let {
                save(BatchEndChange.Attention(it.reason, it.from?.let(::LooseDate)))
            }
            is BatchAction.ClearFlag -> when {
                now.flag == null -> emptyList()
                !MarkChanges.isShown(action.since, action.reason, StoredFlag(outcomeView(row.data))) -> null
                else -> save(BatchEndChange.Attention(null, null))
            }
            is BatchAction.Spares -> {
                require(action.count >= 0) { "count" }
                val spare = now.data.spare
                // More than are left would be stored as fewer than was typed
                if (action.count > now.data.batch.remainingCount || spare != action.was && spare != action.count) null
                else save(BatchEndChange.Spares(action.count))
            }
            is BatchAction.Hide -> save(BatchEndChange.PublicVisibility(!action.on))
            BatchAction.Delete -> save(BatchEndChange.ConfirmedDelete)
        }
    }
}
