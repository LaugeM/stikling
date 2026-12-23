package app.stikling.core.propagations

import app.stikling.core.measurements.webField
import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.displayName
import app.stikling.core.today.RoundSchedule
import app.stikling.core.sync.latestSettings
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** The actions appear in this order on the web. Links are choices, not writes. */
enum class BatchEndMenu { Edit, Share, AddFile, Attention, Verdict, OfferSpares, Leaf, PrintLabel, Wake, Rest, Delete }
enum class BatchUnitAction { GiveAway, Split, Failed }

/** Read-only sheet fields. Unknown web enum numbers are not interpreted as today's enum defaults. */
class BatchEndSubject internal constructor(
    private val details: Propagation, val typeCode: String, val stageCode: String, val mediumCode: String,
) {
    val type = DotNetEnum.parse(typeCode, PropagationType.entries)
    val stage = DotNetEnum.parse(stageCode, PropagationStage.entries)
    val medium = DotNetEnum.parse(mediumCode, GrowingMedium.entries)
    val id get() = details.id
    val isActive get() = stage != PropagationStage.Done && stage != PropagationStage.Failed
    val isDormant get() = details.isDormant
    val dormantSince get() = details.dormantSince
    val startedOn get() = details.startedOn
    val remainingCount get() = details.remainingCount
    fun displayName(language: String) = details.displayName(language)
}

data class BatchEndSheetData(
    val batch: BatchEndSubject,
    val role: CollectionRole,
    val today: LocalDate,
    val menu: List<BatchEndMenu>,
    val unitActions: List<BatchUnitAction>,
    val spare: Int,
    val verdict: BatchVerdict?,
    val verdictReason: String?,
    val verdictRating: Int?,
    val hiddenFromPublicPage: Boolean,
    val reminder: BatchReminderChoices,
) {
    fun displayName(language: String) = batch.displayName(language)
    val defaultCount get() = 1
    /** Refuse a stale form whose subject changed before save. The writer validates the fresh counts. */
    fun writes(change: BatchEndChange, latest: RawRecord, writer: PropagationOutcomes): List<RecordWrite> {
        require(role == CollectionRole.Editor && latest.key.kind == "propagations" && latest.key.id == batch.id)
        return writer.applyBatchEnd(change, latest)
    }
    val dateMin get() = batch.startedOn
    val dateMax get() = today
    fun dateFits(day: LocalDate) = day in dateMin..dateMax
    fun dormancyDateFits(day: LocalDate) = day <= today
    fun verdictSaveEnabled(choice: BatchVerdict?, busy: Boolean) = BatchEndMenu.Verdict in menu && !busy && choice != null
    val defaultDate get() = today
    val showUnitCount get() = batch.remainingCount > 1
    val maxSplit get() = batch.remainingCount - 1
    val showSplitCount get() = maxSplit > 1
    val splitStages get() = listOf(PropagationStage.Started, PropagationStage.Rooting, PropagationStage.Rooted)
    val defaultSplitStage get() = if (batch.stage == PropagationStage.Started) PropagationStage.Rooting else PropagationStage.Rooted
    val failureReasons get() = OutcomeFailure.entries
    val verdictChoices get() = BatchVerdict.entries
    val ratingChoices get() = 1..5
    val canClearVerdict get() = verdict != null
    fun countIsValid(count: Int) = count in 1..batch.remainingCount
    fun finishes(count: Int) = count >= batch.remainingCount
    fun splitCountIsValid(count: Int) = count in 1..maxSplit
    fun unitSaveEnabled(action: BatchUnitAction, count: Int, busy: Boolean, sold: Boolean = false, price: String? = null) =
        action in unitActions && !busy && when (action) {
            BatchUnitAction.Split -> splitCountIsValid(count)
            BatchUnitAction.Failed -> countIsValid(count)
            BatchUnitAction.GiveAway -> countIsValid(count) && BatchEndRules.priceIsValid(sold, price)
        }
}

/** Loads the batch and the person's round schedule before returning any form choices. */
class BatchEndSheetLoader(
    private val store: RecordStore, private val collection: RecordSpace,
    private val person: RecordSpace, private val zone: TimeZone,
) {
    suspend fun load(id: String, role: CollectionRole, today: LocalDate): BatchEndSheetData? = standing(id, role, today)?.data

    /** The same with its flag, for the marks and the menu on its page. Null when it is gone. */
    suspend fun standing(id: String, role: CollectionRole, today: LocalDate): BatchStanding? {
        val batchId = requireNotNull(guid(id))
        val row = store.find(RecordKey(collection, "propagations", batchId)) ?: return null
        if (row.data.webField("deletedAt")?.let { it != JsonNull } == true) return null
        val settings = store.latestSettings(person, zone)?.data
        // Round days that can't be read mean no round days, not a sheet that fails to open
        val days = try {
            settings?.takeUnless { it.webField("deletedAt")?.let { v -> v != JsonNull } == true }
                ?.webField("roundDays")?.takeUnless { it == JsonNull }?.jsonArray?.mapNotNull {
                    val name = requireNotNull(outcomeEnum<Weekday>(it))
                    // Only actual weekdays can match one of the next seven dates.
                    DotNetEnum.parse(name, Weekday.entries)
                }
        } catch (_: kotlinx.serialization.SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: NoSuchElementException) {
            null
        }
        return BatchStanding.read(row.data, role, today, RoundSchedule.next(days, today), zone)
    }

    companion object {
        internal fun read(raw: JsonObject, role: CollectionRole, today: LocalDate, nextRound: LocalDate?, zone: TimeZone): BatchEndSheetData? {
            if (raw.webField("deletedAt")?.let { it != JsonNull } == true) return null
            val fields = outcomeView(raw)
            // Decode the non-enum fields using the existing reader. No write is made from this projection.
            val details = RecordReader(zone).decode<Propagation>(JsonObject(fields - setOf("type","stage","medium"))) ?: return null
            val batch = BatchEndSubject(details, fields.getValue("type").jsonPrimitive.content,
                fields.getValue("stage").jsonPrimitive.content, fields.getValue("medium").jsonPrimitive.content)
            val verdict = fields["verdict"]?.jsonPrimitive?.contentOrNull?.let(BatchVerdict::valueOf)
            val storedSpare = fields["spareCount"]?.jsonPrimitive?.intOrNull ?: 0
            return BatchEndSheetData(batch, role, today, BatchEndRules.menu(batch, role, verdict),
                if (role != CollectionRole.Editor || !batch.isActive) emptyList() else buildList {
                    add(BatchUnitAction.GiveAway)
                    if (batch.remainingCount >= 2) add(BatchUnitAction.Split)
                    add(BatchUnitAction.Failed)
                }, if (batch.isActive) storedSpare.coerceIn(0, batch.remainingCount.coerceAtLeast(0)) else 0,
                verdict, fields["verdictReason"]?.jsonPrimitive?.contentOrNull, fields["verdictRating"]?.jsonPrimitive?.intOrNull,
                fields["hiddenFromPublicPage"]?.jsonPrimitive?.boolean ?: false,
                BatchReminderChoices.forBatch(details, today, nextRound))
        }
    }
}
