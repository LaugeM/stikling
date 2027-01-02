package app.stikling.treatments

import app.stikling.ActiveRecords
import app.stikling.core.edits.*
import app.stikling.core.problems.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

/** A plan or round changed while the form was open. Keep the draft, never revive the record. */
internal class TreatmentChanged : Exception()

internal fun JsonObject.field(name: String): JsonElement? = webField(name)

private fun RawRecord.live() = data.field("deletedAt").let { it == null || it == JsonNull }

/** Desired states, not toggle commands. Retrying a tick cannot undo it. */
internal data class TickChange(val ids: List<String>, val on: Boolean)

internal class TreatmentSession(
    private val store: RecordStore,
    val owner: ActiveRecords,
    private val language: String,
    private val isCurrent: () -> Boolean,
    private val signal: () -> Unit,
    private val clock: Clock = Clock.System,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) {
    private val role = if (owner.canEdit) CollectionRole.Editor else owner.role ?: CollectionRole.Viewer
    private fun context(id: String) = WriteContext(owner.space, clock.now(), zone, owner.personId) { id }
    private fun checkOwner() = check(isCurrent()) { "The collection is no longer open." }
    private fun mayWrite() { checkOwner(); check(owner.canEdit) }

    suspend fun plans(): TreatmentPlanPage {
        checkOwner()
        return TreatmentPlanLoader(store, owner.space).load(role, language).also { checkOwner() }
    }

    private suspend fun row(kind: String, id: String) = store.find(RecordKey(owner.space, kind, id))

    /** Returns the previous outcome on a lost acknowledgement, without second writes or signals. */
    private suspend fun commit(before: RawRecord?, after: RawRecord?): Boolean {
        mayWrite()
        if (after == null || after == before) return false
        try {
            store.saveLocal(listOf(after))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (store.find(after.key) != after) throw failure
        }
        // This belongs to the collection actually written, even if a different screen is now visible.
        signal()
        return true
    }

    suspend fun savePlan(id: String, initial: String?, draft: TreatmentPlanDraft, answers: EditAnswers = EditAnswers()) = store.withPullLock {
        mayWrite()
        require(draft.errors().isEmpty())
        val ctx = context(id)
        val current = row("treatmentPlans", id)
        if (initial == null) {
            val wanted = (draft.save(ctx, role) as RecordWrite.New).record
            if (current != null) {
                if (!current.live()) throw TreatmentChanged()
                // A restored creation may have committed before the screen received its result.
                val same = listOf("name", "steps", "repeatAfterDays", "notes").all {
                    current.data.field(it) == wanted.data.field(it)
                }
                if (!same) throw TreatmentChanged()
                false
            } else commit(null, wanted)
        } else {
            val opened = RawRecord.read(owner.space, "treatmentPlans", initial)
            require(opened.key.id == id)
            val base = EditBase.of(current, opened, answers, ctx)
            val change = draft.save(ctx, role, opened) as RecordWrite.Edit
            val wanted = opened.edit(change.edits)
            val fields = listOf("name", "steps", "repeatAfterDays", "notes")
            fun values(row: RawRecord) = JsonObject(fields.associateWith { row.data.field(it) ?: JsonNull })
            val newer = values(base.row)
            val merged = EditShape().merge(values(opened), values(wanted), newer, answers)
            if (merged == newer && !base.comesBack) return@withPullLock false
            // A step can have fields added by a newer app. Keep those even when choosing our step order.
            val fresh = TreatmentPlanDraft.read(base.row.data).steps.associateBy { it.id }
            val plan = TreatmentPlanDraft.read(merged)
            val restored = plan.copy(steps = plan.steps.map { step ->
                fresh[step.id]?.let { step.copy(original = it.original) } ?: step
            })
            val write = restored.save(ctx, role, base.row) as RecordWrite.Edit
            commit(current, base.row.editToSave(write.edits))
        }
    }

    suspend fun deletePlan(id: String, initial: String) = store.withPullLock {
        mayWrite()
        val current = row("treatmentPlans", id) ?: return@withPullLock false
        if (!current.live()) return@withPullLock false
        if (current != RawRecord.read(owner.space, "treatmentPlans", initial)) throw TreatmentChanged()
        val write = TreatmentPlanEntry(current, TreatmentPlanDraft.read(current.data)).delete(context(id), role).single() as RecordWrite.Edit
        commit(current, current.editToSave(write.edits))
    }

    suspend fun round(caseId: String, knownId: String?, draftId: String, previous: String? = null): TreatmentChecklistPage? {
        checkOwner()
        val ctx = context(draftId)
        // A process may have stopped between the database commit and saving the new route id.
        val pinnedId = knownId ?: row("pestTreatments", draftId)?.key?.id
        // A restored draft may still need the question about a deletion. Saving always reads storage again.
        val restored = if (previous != null && pinnedId != null && row("pestTreatments", pinnedId)?.live() != true)
            RawRecord.read(owner.space, "pestTreatments", previous) else null
        return TreatmentChecklistLoader(store, ctx).load(caseId, pinnedId, ctx.now.toLocalDateTime(zone).date, language, role, restored)
            .also { p ->
                p?.progress
                // Check the typed editors' fields before Compose reads them.
                p?.entry?.apply { ticks; recipeId; typedWhat; notes }
                checkOwner()
            }
    }

    /**
     * Re-read everything under the pull lock. Only the user's chosen plants and edited details change. [picked] is the
     * records named with an @ in the notes, when the picker added one.
     */
    suspend fun changeRound(
        opened: TreatmentRoundEntry,
        recipeChanged: Boolean, recipeId: String?, what: String?, noteChanged: Boolean, notes: String?,
        tick: TickChange?, displayedRecipe: TreatmentPlanChoice? = null, answers: EditAnswers = EditAnswers(),
        picked: List<JsonObject>? = null,
    ): String? = store.withPullLock {
        mayWrite()
        val stored = row("pestTreatments", opened.id)
        val ctx = context(opened.id)
        val base = opened.original?.let { EditBase.of(stored, it, answers, ctx) }
        val page = if (base?.comesBack == true) {
            // Validate the case and its current plants before putting a deleted treatment back.
            TreatmentChecklistLoader(store, ctx).load(opened.caseId, opened.id, ctx.now.toLocalDateTime(zone).date,
                language, role, base.row)
        } else if (stored == null && opened.original == null) {
            // Another device can have started its own round since this one was opened.
            TreatmentChecklistLoader(store, ctx).load(opened.caseId, null, ctx.now.toLocalDateTime(zone).date,
                language, role, startNew = true)
        } else round(opened.caseId, stored?.key?.id, opened.id)
        if (page == null) throw TreatmentChanged()
        var entry = page.entry
        if (entry.id != opened.id) throw TreatmentChanged()
        if (opened.original == null && listOf("occurredOn", "planStepId", "planRound").any {
                opened.fields.field(it) != entry.fields.field(it)
            }) throw TreatmentChanged()
        // For a new treatment the copied recipe and wait are facts about what the person saw.
        // Refresh eligibility and the case/step above, not the contents of that snapshot.
        if (stored == null && opened.original == null) entry = entry.copy(fields = opened.fields)
        val recipeFields = listOf("recipeId", "what", "ingredients", "method", "daysBeforeEating")
        var mine = opened
        if (recipeChanged) {
            val recipe = recipeId?.let { id ->
                displayedRecipe?.takeIf { it.id.equals(id, true) } ?: throw TreatmentChanged()
            }
            mine = mine.useRecipe(recipe, what)
        }
        if (noteChanged) mine = mine.note(notes)
        if (picked != null) mine = mine.pick(picked)
        // The words and the names they mention are chosen as one, so a record is never left with one of each side
        val wordsFields = listOf("notes", "mentions")
        if (recipeChanged || noteChanged || picked != null) {
            val fields = recipeFields + wordsFields
            fun details(row: TreatmentRoundEntry) = JsonObject(fields.associateWith { row.fields.field(it) ?: JsonNull })
            val newer = details(entry)
            val groups = listOf(recipeFields, wordsFields)
            val merged = EditShape(groups = groups).merge(details(opened), details(mine), newer, answers)
            val changed = merged.filter { (k, v) -> v != newer[k] }
            entry = entry.withDetailChanges(JsonObject(changed))
        }
        val initial = entry.original
        var result = initial
        if (initial != null && (recipeChanged || noteChanged || picked != null) && entry.fields != page.entry.fields) {
            val write = entry.write(ctx, role, tick = false) as? RecordWrite.Edit
            if (write != null) {
                result = initial.editToSave(write.edits)
                entry = entry.copy(original = result, fields = result.data)
            }
        }
        if (tick != null) {
            val visible = page.groups.flatMap { it.rows }.map { it.id }.toSet()
            if (tick.ids.isEmpty() || tick.ids.any { it !in visible }) throw TreatmentChanged()
            val old = entry.ticks.orEmpty()
            // Preserve out-of-view ids and ordering when a retry is already satisfied.
            if (tick.ids.any { (it in old) != tick.on }) {
                entry = entry.withTicks(TreatmentTicks.group(old, tick.ids, tick.on))
                result = when (val write = checkNotNull(entry.write(ctx, role, tick = true))) {
                    is RecordWrite.New -> write.record
                    is RecordWrite.Edit -> requireNotNull(result).editToSave(write.edits)
                }
            }
        }
        if (base?.comesBack == true && result == base.row) {
            // Even a trimmed note or an already satisfied tick must outrank the deletion.
            result = (base.writes(emptyList(), ctx).single() as RecordWrite.New).record
        }
        commit(stored, result)
        result?.key?.id
    }
}
