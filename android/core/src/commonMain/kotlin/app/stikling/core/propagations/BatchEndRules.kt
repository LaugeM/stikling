package app.stikling.core.propagations

import app.stikling.core.model.*
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.plantform.formText
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import kotlinx.datetime.*
import kotlinx.serialization.json.JsonPrimitive

enum class BatchEndDestination { Close, Stage, More, PassOn, NewBatch, BatchList }
enum class BatchEndResult { Saved, BeforeWriteFailed, HistoryFailed }

data class BatchEndAfterSave(
    val destination: BatchEndDestination, val reload: Boolean, val keepSplitId: Boolean = false,
)

object BatchEndRules {
    fun menu(batch: BatchEndSubject, role: CollectionRole, verdict: BatchVerdict?): List<BatchEndMenu> = buildList {
        val edit = role == CollectionRole.Editor
        if (edit) add(BatchEndMenu.Edit)
        add(BatchEndMenu.Share)
        if (edit) {
            add(BatchEndMenu.AddFile)
            if (batch.isActive) add(BatchEndMenu.Attention)
            if (batch.type in listOf(PropagationType.Seed, PropagationType.Cutting) || verdict != null) add(BatchEndMenu.Verdict)
            if (batch.isActive) add(BatchEndMenu.OfferSpares)
            add(BatchEndMenu.Leaf)
        }
        add(BatchEndMenu.PrintLabel)
        if (edit) {
            if (batch.isActive) add(if (batch.isDormant) BatchEndMenu.Wake else BatchEndMenu.Rest)
            add(BatchEndMenu.Delete)
        }
    }

    /**
     * A price as the rules read it, from what was typed in the person's language: Danish "1.500" and English "1,500"
     * are both 1500. Null when nothing was typed. What can't be read is kept as it is, so [priceIsValid] refuses it.
     */
    fun typedPrice(text: String, danish: Boolean): String? = text.trim().ifEmpty { null }?.let {
        (PlantFormUnits(danish = danish).read("soldPrice", it) as? JsonPrimitive)?.content ?: it
    }

    fun priceIsValid(sold: Boolean, price: String?) = !sold || price == null ||
        runCatching { storedDecimal(JsonPrimitive(price))?.startsWith("-") == false }.getOrDefault(false)

    fun pickedReason(current: OutcomeFailure?, picked: OutcomeFailure) = picked.takeUnless { it == current }
    fun pickedRating(current: Int?, picked: Int): Int? {
        require(picked in 1..5)
        return picked.takeUnless { it == current }
    }

    /** The web reloads after the counts were written, even if a later history write failed. */
    fun afterUnits(action: BatchUnitAction, result: BatchEndResult, accountAvailable: Boolean): BatchEndAfterSave =
        when {
            result == BatchEndResult.BeforeWriteFailed -> BatchEndAfterSave(BatchEndDestination.Close, false, action == BatchUnitAction.Split)
            action == BatchUnitAction.Split && result == BatchEndResult.Saved -> BatchEndAfterSave(BatchEndDestination.NewBatch, false)
            action == BatchUnitAction.GiveAway && accountAvailable -> BatchEndAfterSave(BatchEndDestination.PassOn, true)
            else -> BatchEndAfterSave(BatchEndDestination.Close, true)
        }
}

/** Inputs to the existing writers. Always supply the latest row, never the copy used to open a sheet. */
sealed interface BatchEndChange {
    data class Failed(val count: Int, val reason: OutcomeFailure?, val note: String?, val on: LocalDate) : BatchEndChange
    data class Given(val count: Int, val recipient: String?, val sold: Boolean, val price: String?, val on: LocalDate) : BatchEndChange
    data class Split(val count: Int, val stage: PropagationStage, val on: LocalDate, val reservedId: String, val language: String) : BatchEndChange
    data class Rest(val since: LocalDate?) : BatchEndChange
    data class Verdict(val choice: BatchVerdict?, val reason: String?, val rating: Int?) : BatchEndChange
    data class Attention(val reason: String?, val from: LooseDate?) : BatchEndChange
    data class Spares(val count: Int) : BatchEndChange
    data class PublicVisibility(val shown: Boolean) : BatchEndChange
    data object ConfirmedDelete : BatchEndChange
}

fun PropagationOutcomes.applyBatchEnd(change: BatchEndChange, latest: RawRecord): List<RecordWrite> =
    when (change) {
        is BatchEndChange.Failed -> markFailed(latest, change.count, change.reason, change.note, change.on)
        is BatchEndChange.Given -> {
            require(BatchEndRules.priceIsValid(change.sold, change.price))
            giveAway(latest, change.count, change.recipient, change.on, change.price.takeIf { change.sold })
        }
        is BatchEndChange.Split -> splitOff(latest, change.count, change.stage, change.on, change.reservedId, change.language)
        is BatchEndChange.Rest -> setDormant(latest, change.since)
        is BatchEndChange.Verdict -> setVerdict(latest, change.choice, change.reason, change.rating)
        is BatchEndChange.Attention -> {
            // Only the explicit Clear action supplies null. A blank form submission must not clear the flag.
            require(change.reason == null || formText(change.reason) != null)
            setAttention(latest, change.reason, change.from)
        }
        is BatchEndChange.Spares -> setSpare(latest, change.count)
        is BatchEndChange.PublicVisibility -> setHiddenFromPublicPage(latest, !change.shown)
        BatchEndChange.ConfirmedDelete -> delete(latest)
    }

data class BatchReminderChoices(
    val today: LocalDate, val nextRound: LocalDate?, val reason: String?, val waiting: LooseDate?,
    val options: List<String>, val initialChoice: String, val initialDay: LocalDate?,
) {
    val later get() = waiting != null
    fun from(later: Boolean, choice: String, day: LocalDate?): LooseDate? {
        if (!later || choice !in options) return null
        return when (choice) {
            ROUND -> nextRound?.let { LooseDate(it.toString()) }
            DAY -> day?.takeIf { it > today }?.let { LooseDate(it.toString()) }
            else -> LooseDate(choice)
        }
    }
    fun canSave(reason: String?, later: Boolean, choice: String, day: LocalDate?, busy: Boolean) =
        !busy && formText(reason) != null && (!later || from(true, choice, day) != null)

    companion object {
        const val ROUND = "round"
        const val DAY = "day"
        fun forBatch(batch: Propagation, today: LocalDate, nextRound: LocalDate?): BatchReminderChoices {
            val flag = batch.attention
            val waiting = batch.attentionLater?.takeIf { flag != null && flag.since == it.flagSince }
                ?.from?.takeIf { it.start > today }
            val savedMonth = waiting?.text?.trim()?.takeIf { it.length == 7 }
            val options = buildList {
                if (nextRound != null) add(ROUND)
                for (i in 1..11) add(LocalDate(today.year, today.month, 1).plus(i, DateTimeUnit.MONTH).toString().take(7))
                if (savedMonth != null && savedMonth !in this) add(savedMonth)
                add(DAY)
            }
            val choice = when {
                waiting == null -> options.first()
                savedMonth != null -> savedMonth
                nextRound == waiting.start -> ROUND
                else -> DAY
            }
            return BatchReminderChoices(today, nextRound, flag?.reason, waiting, options, choice, waiting?.start?.takeIf { choice == DAY })
        }
    }
}
