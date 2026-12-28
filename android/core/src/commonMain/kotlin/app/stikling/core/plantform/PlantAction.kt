package app.stikling.core.plantform

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.propagations.PotChoice
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.hasValue
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonPrimitive

/**
 * One thing done with a plant from the menu on its page. Where a sheet showed what the plant had, the action brings that
 * along, so only what the person changed is written over what is stored by then.
 */
sealed interface PlantAction {
    /** A move, its tags or what it needs a hand with. They are changed as the plant's form changes them. */
    data class Form(val draft: PlantFormDraft) : PlantAction
    /**
     * [was] is the day the sheet showed it in quarantine since, and [wasDays] the length. A new day keeps the length it
     * has. With the same day it is the length that is replaced.
     */
    data class Quarantine(val since: LocalDate, val days: Int, val was: LocalDate? = null, val wasDays: Int? = null) : PlantAction
    data object EndQuarantine : PlantAction
    data class StartMove(val since: LocalDate, val to: String, val checkWeeks: Int) : PlantAction
    /** Ticks a step of the move that started on [move], gives it another day, or unticks it with a null [on]. */
    data class SetStep(val move: LocalDate, val step: MoveStep, val was: LocalDate?, val on: LocalDate?) : PlantAction
    data class StopMove(val move: LocalDate) : PlantAction
    /** [was] is the day the sheet showed it as dormant since. */
    data class Rest(val since: LocalDate, val was: LocalDate? = null) : PlantAction
    data object WakeUp : PlantAction
    data class Verdict(val was: PlantVerdict, val now: PlantVerdict) : PlantAction
    /** Changes the flag that was raised on [since], or raises one when [was] is null. */
    data class Flag(val was: PlantFlag?, val now: PlantFlag, val since: LocalDate? = null) : PlantAction
    /** Takes away the flag that was raised on [since] and said [reason]. */
    data class ClearFlag(val since: LocalDate?, val reason: String) : PlantAction
    data class Favourite(val on: Boolean) : PlantAction
    data class Hide(val on: Boolean) : PlantAction
    data class Spare(val mark: String?) : PlantAction
    data class NameNote(val note: String) : PlantAction
    /** [of] is how many the plant stood for when the sheet opened, so a loss logged elsewhere in the meantime isn't counted twice. */
    data class SomeDied(val count: Int, val of: Int, val on: LocalDate) : PlantAction
    data class GaveSome(val count: Int, val of: Int, val to: String?, val on: LocalDate) : PlantAction
    data class SplitOff(val count: Int, val of: Int, val nickname: String?, val on: LocalDate) : PlantAction
    data class PotTogether(val into: String, val on: LocalDate) : PlantAction
    /** Takes it out of the pot of [from]. */
    data class TakeOut(val from: String?, val on: LocalDate, val innerPotId: String?) : PlantAction
    data object Delete : PlantAction
}

sealed interface PlantActionOutcome {
    /** What to save, in order and in one go. Empty when it is that way already. */
    data class Save(val writes: List<RecordWrite>) : PlantActionOutcome
    /** The plant, or something the action needs, isn't as it was when the person chose this. */
    data object Changed : PlantActionOutcome
    /** The plant is no longer in the collection. */
    data object Gone : PlantActionOutcome
}

/** Turns an action into its writes, from the records as they are now. A refusal is an [IllegalArgumentException]. */
object PlantActionPlan {
    /** These work on any plant. The rest is for one that is here on its own. */
    private fun needsCollection(action: PlantAction) = when (action) {
        is PlantAction.TakeOut, PlantAction.Delete, is PlantAction.Favourite, is PlantAction.NameNote -> false
        else -> true
    }

    fun plan(
        action: PlantAction, plantId: String, now: PlantFormRecords, role: CollectionRole, ctx: WriteContext, danish: Boolean,
        /** A pot's name as the history has it, in centimetres. */
        potName: (PotChoice) -> String,
    ): PlantActionOutcome {
        require(role == CollectionRole.Editor) { "role" }
        val plants = now.raw(RecordKinds.plants)
        val plant = plants.firstOrNull { it.key.id == plantId }?.takeUnless { it.data.hasValue("deletedAt") } ?: return PlantActionOutcome.Gone
        check(PlantRecordRules.readable(plant.data)) { "The plant can't be read." }
        val row = PlantRow(plant.data)
        if (needsCollection(action) && !row.inCollection) return PlantActionOutcome.Changed
        if (action is PlantAction.Form) return form(action.draft, plantId, now, role, ctx, danish, potName)
        val lookups = now.lookups(emptyList(), potName)
        val changed = PlantActionOutcome.Changed
        fun save(writes: List<RecordWrite>) = PlantActionOutcome.Save(writes)
        val move = row.day("transitionSince")
        return when (action) {
            is PlantAction.Form -> error("Handled above.")
            is PlantAction.Quarantine -> {
                val stored = row.day("quarantinedSince")
                val length = row.whole("quarantineDays")
                val sameDay = stored != null && stored == action.was && stored == action.since
                if (stored != action.was && (stored != action.since || length != action.days)) changed
                else if (sameDay && length != action.wasDays && length != action.days) changed
                else if (sameDay) save(PlantActionWrites.setQuarantineDays(plant, action.days, lookups, role, ctx))
                else if (stored != null) save(PlantActionWrites.setQuarantine(plant, action.since, action.days, lookups, role, ctx))
                else {
                    // The rule keeps a length that is stored already, and here the length was just chosen
                    val days = RecordWrite.Edit(plant.key, listOf(JsonEdit.Set(listOf(JsonStep.Field("quarantineDays")), JsonPrimitive(action.days))))
                    save(listOf(days) + PlantActionWrites.setQuarantine(plant.edit(days.edits), action.since, action.days, lookups, role, ctx))
                }
            }
            PlantAction.EndQuarantine -> save(PlantActionWrites.setQuarantine(plant, null, null, lookups, role, ctx))
            is PlantAction.StartMove -> if (move != null && !row.transitionSettled) changed
                else save(PlantActionWrites.startTransition(plant, action.since, action.to, action.checkWeeks, lookups, role, ctx))
            is PlantAction.SetStep -> {
                val stored = row.day(action.step.field)
                if (move != action.move || stored != action.was && stored != action.on) changed
                else save(PlantActionWrites.setTransitionStep(plant, action.step.name, action.on, lookups, role, ctx))
            }
            is PlantAction.StopMove -> if (move != action.move || row.transitionSettled) changed
                else save(PlantActionWrites.stopTransition(plant, lookups, role, ctx))
            is PlantAction.Rest -> if (!MarkChanges.rests(action.was, action.since, row.day("dormantSince"))) changed
                else save(PlantActionWrites.setDormant(plant, action.since, lookups, role, ctx))
            PlantAction.WakeUp -> save(PlantActionWrites.setDormant(plant, null, lookups, role, ctx))
            is PlantAction.Verdict -> MarkChanges.verdict(action.was, action.now, standing(plant, ctx).verdict)?.let { now ->
                save(PlantActionWrites.setVerdict(plant, now.verdict, now.reason, now.rating, lookups, role, ctx))
            } ?: changed
            is PlantAction.Flag -> MarkChanges.flag(action.was, action.now, action.since, StoredFlag(plant.data), ctx.now.toLocalDateTime(ctx.zone).date)?.let { now ->
                save(PlantActionWrites.setAttention(plant, now.reason, now.from, role, ctx))
            } ?: changed
            is PlantAction.ClearFlag -> {
                val stored = StoredFlag(plant.data)
                if (stored.flag == null) save(emptyList())
                else if (!MarkChanges.isShown(action.since, action.reason, stored)) changed
                else save(PlantActionWrites.setAttention(plant, null, null, role, ctx))
            }
            is PlantAction.Favourite -> save(PlantActionWrites.setFavourite(plant, action.on, role, ctx))
            is PlantAction.Hide -> save(PlantActionWrites.setHiddenFromPublicPage(plant, action.on, role, ctx))
            is PlantAction.Spare -> save(PlantActionWrites.setSpare(listOf(plant), action.mark, role, ctx))
            is PlantAction.NameNote -> if (formText(row.text("nameNote")) != null) changed
                else save(PlantActionWrites.setNameNote(plant, action.note, role, ctx))
            is PlantAction.SomeDied -> if (action.of != row.howMany || action.count >= row.howMany) changed
                else save(PlantActionWrites.someDied(plant, action.count, action.on, role, ctx))
            is PlantAction.GaveSome -> if (action.of != row.howMany || action.count >= row.howMany) changed
                else save(PlantActionWrites.gaveSomeAway(plant, action.count, action.to, action.on, role, ctx))
            is PlantAction.SplitOff -> if (action.of != row.howMany || action.count >= row.howMany) changed
                else save(PlantActionWrites.splitOff(plant, action.count, action.nickname, action.on, role, ctx, danish))
            is PlantAction.PotTogether -> {
                val into = plants.firstOrNull { it.key.id == action.into }?.takeUnless { it.data.hasValue("deletedAt") }
                if (into == null || !PlantRow(into.data).inCollection) changed
                else save(PottedTogetherWrites.potTogether(plant, into, plants, action.on, role, ctx, lookups))
            }
            is PlantAction.TakeOut -> if (action.from == null || row.id("pottedWithPlantId") != action.from) changed
                else save(PottedTogetherWrites.takeOut(plant, plants, action.on, role, ctx, action.innerPotId, lookups))
            PlantAction.Delete -> save(PottedTogetherWrites.delete(plantId, plants, role, ctx))
        }
    }

    private fun standing(plant: RawRecord, ctx: WriteContext) = checkNotNull(PlantStanding.read(plant, emptyList(), ctx.zone))

    private fun form(draft: PlantFormDraft, plantId: String, now: PlantFormRecords, role: CollectionRole, ctx: WriteContext, danish: Boolean,
                     potName: (PotChoice) -> String): PlantActionOutcome {
        require(!draft.isNew && draft.id == plantId) { "record" }
        if (!draft.changed) return PlantActionOutcome.Save(emptyList())
        fun plan(answers: EditAnswers) = PlantFormSave.plan(draft, now, emptyList(), role, ctx, danish, answers, potName)
        val outcome = try { plan(EditAnswers()) } catch (e: AskFirst) {
            // The one thing the sheet is for was picked just now, so it goes before what another device made of it
            val newer = e.question as? EditQuestion.Newer ?: throw e
            plan(newer.conflicts.fold(EditAnswers()) { answers, conflict -> answers.pick(conflict, EditChoice.Mine) })
        }
        return when (outcome) {
            is PlantFormOutcome.Save -> PlantActionOutcome.Save(outcome.records.map { RecordWrite.New(it) })
            is PlantFormOutcome.Refused -> {
                require(outcome.errors.any { it.problem == PlantFormProblem.PlaceGone }) { "invalid" }
                PlantActionOutcome.Changed
            }
            PlantFormOutcome.Gone, PlantFormOutcome.SavedBefore -> PlantActionOutcome.Gone
        }
    }
}
