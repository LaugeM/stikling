package app.stikling.core.plantform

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
    data class Quarantine(val since: LocalDate, val days: Int) : PlantAction
    data object EndQuarantine : PlantAction
    data class StartMove(val since: LocalDate, val to: String, val checkWeeks: Int) : PlantAction
    /** Ticks a step of the move that started on [move], gives it another day, or unticks it with a null [on]. */
    data class SetStep(val move: LocalDate, val step: MoveStep, val was: LocalDate?, val on: LocalDate?) : PlantAction
    data class StopMove(val move: LocalDate) : PlantAction
    data class Rest(val since: LocalDate) : PlantAction
    data object WakeUp : PlantAction
    data class Verdict(val was: PlantVerdict, val now: PlantVerdict) : PlantAction
    /** Changes the flag that was raised on [since], or raises one when [was] is null. */
    data class Flag(val was: PlantFlag?, val now: PlantFlag, val since: LocalDate? = null) : PlantAction
    /** Takes the flag that was raised on [since] away. */
    data class ClearFlag(val since: LocalDate?) : PlantAction
    data class Favourite(val on: Boolean) : PlantAction
    data class Hide(val on: Boolean) : PlantAction
    data class Spare(val mark: String?) : PlantAction
    data class NameNote(val note: String) : PlantAction
    /** [of] is how many the plant stood for when the sheet opened, so a loss logged elsewhere in the meantime isn't counted twice. */
    data class SomeDied(val count: Int, val of: Int, val on: LocalDate) : PlantAction
    data class GaveSome(val count: Int, val of: Int, val to: String?, val on: LocalDate) : PlantAction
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
        // These follow the other plants, so one that can't be read is an error and not a refusal
        if (action is PlantAction.PotTogether || action is PlantAction.TakeOut || action == PlantAction.Delete)
            check(plants.all { PlantRecordRules.readable(it.data) }) { "A plant can't be read." }

        return when (action) {
            is PlantAction.Form -> error("Handled above.")
            is PlantAction.Quarantine -> if (row.day("quarantinedSince") != null) changed else {
                // The rule keeps a length that is stored already, and here the length was just chosen
                val days = RecordWrite.Edit(plant.key, listOf(JsonEdit.Set(listOf(JsonStep.Field("quarantineDays")), JsonPrimitive(action.days))))
                save(listOf(days) + PlantActionWrites.setQuarantine(plant.edit(days.edits), action.since, action.days, lookups, role, ctx))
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
            is PlantAction.Rest -> if (row.day("dormantSince") != null) changed
                else save(PlantActionWrites.setDormant(plant, action.since, lookups, role, ctx))
            PlantAction.WakeUp -> save(PlantActionWrites.setDormant(plant, null, lookups, role, ctx))
            is PlantAction.Verdict -> {
                val stored = standing(plant, ctx).verdict
                // What was typed belongs to the answer it was typed for
                val answers = listOf(action.was.verdict, action.now.verdict)
                val now = PlantVerdict(pick(action.was.verdict, action.now.verdict, stored.verdict),
                    pick(formText(action.was.reason), formText(action.now.reason), stored.reason), pick(action.was.rating, action.now.rating, stored.rating))
                // Taking the answer away takes its reason too, whatever that says
                val reworded = action.now.verdict != null && (bothChanged(formText(action.was.reason), formText(action.now.reason), formText(stored.reason)) ||
                    bothChanged(action.was.rating, action.now.rating, stored.rating))
                if (stored.verdict !in answers || reworded) changed
                else save(PlantActionWrites.setVerdict(plant, now.verdict, now.reason, now.rating, lookups, role, ctx))
            }
            is PlantAction.Flag -> {
                val standing = standing(plant, ctx)
                val stored = standing.flag
                val was = action.was
                val reason = pick(was?.reason?.let(::formText), formText(action.now.reason), stored?.reason)
                // A day that has come counts as none on every side, as the sheet shows it
                val today = ctx.now.toLocalDateTime(ctx.zone).date
                fun waits(from: String?) = from?.takeIf { stillAhead(it, today) }
                val from = if (waits(action.now.from) == waits(was?.from)) stored?.from else action.now.from
                // The flag that was changed is gone, or another device raised another one since
                val another = (was == null) != (stored == null) || was != null && standing.flagSince != action.since
                val reworded = was != null && (bothChanged(formText(was.reason), formText(action.now.reason), formText(stored?.reason)) ||
                    bothChanged(waits(was.from), waits(action.now.from), waits(stored?.from)))
                if (reason == null || another || reworded) changed
                else save(PlantActionWrites.setAttention(plant, reason, from, role, ctx))
            }
            is PlantAction.ClearFlag -> {
                val stored = standing(plant, ctx)
                if (stored.flag == null) save(emptyList())
                else if (stored.flagSince != action.since) changed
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

    /** What the person changed it to, or what is stored when they left it. */
    private fun <T> pick(was: T, now: T, stored: T) = if (now == was) stored else now

    /** Changed both here and on another device since it was opened, and not to the same. */
    private fun <T> bothChanged(was: T, now: T, stored: T) = now != was && stored != was && now != stored

    private fun form(draft: PlantFormDraft, plantId: String, now: PlantFormRecords, role: CollectionRole, ctx: WriteContext, danish: Boolean,
                     potName: (PotChoice) -> String): PlantActionOutcome {
        require(!draft.isNew && draft.id == plantId) { "record" }
        if (!draft.changed) return PlantActionOutcome.Save(emptyList())
        return when (val outcome = PlantFormSave.plan(draft, now, emptyList(), role, ctx, danish, potName)) {
            is PlantFormOutcome.Save -> PlantActionOutcome.Save(outcome.records.map { RecordWrite.New(it) })
            is PlantFormOutcome.Refused -> {
                require(outcome.errors.any { it.problem == PlantFormProblem.PlaceGone }) { "invalid" }
                PlantActionOutcome.Changed
            }
            PlantFormOutcome.Gone, PlantFormOutcome.SavedBefore -> PlantActionOutcome.Gone
        }
    }
}
