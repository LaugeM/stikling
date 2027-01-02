package app.stikling.core.today

import app.stikling.core.edits.AskFirst
import app.stikling.core.model.PropagationCareKind
import app.stikling.core.propagations.PropagationCareWrites
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import kotlinx.datetime.*

sealed interface BoardAction {
    data class AnswerWater(val offer: WaterOffer, val watered: Boolean, val reading: Int? = null) : BoardAction
    data class UndoAnswer(val ticket: WaterTicket) : BoardAction
    data class Complete(val item: ReminderAction) : BoardAction
    data class Empty(val pots: Map<String, String>) : BoardAction
    data class Changed(val id: String, val last: LocalDate?) : BoardAction
    data class Delay(val row: String, val target: Later, val days: Int?) : BoardAction
    data class Reset(val place: String?, val mode: LostMode, val from: LocalDate?, val opened: List<WateringBase>) : BoardAction
    data class UndoWaterDelay(val key: String, val until: LocalDate, val stamp: String) : BoardAction
}

class BoardChanged : Exception()

/** Plans against the records read under the caller’s pull lock. The caller commits the whole list or nothing. */
suspend fun planTodayButton(store: RecordStore, person: RecordSpace, day: LocalDate, action: BoardAction,
                           role: CollectionRole, ctx: WriteContext, language: String = "en"): List<RecordWrite> {
    require(role == CollectionRole.Editor || action.isCareLogAction() && role == CollectionRole.Helper && ctx.createdBy != null)
    val now = ctx.now
    val zone = ctx.zone
    if (now.toLocalDateTime(zone).date != day) throw BoardChanged()
    val data = TodayLoader(store, person).load(ctx.space, day, zone)
    val sections = TodaySections.forDay(data, day, zone, now, language).shown()
    val targets = TodayButtonTargets.of(data, sections)
    suspend fun row(kind: String, id: String) = store.find(RecordKey(ctx.space, kind, id))
    suspend fun delay(key: String, until: LocalDate) =
        RoundWrites.putOff(key, until, row(RecordKinds.putOffs.name, PutOffs.id(key)), ctx)
    val writes = when (action) {
        is BoardAction.AnswerWater -> {
            val due = (sections.waterNow + sections.waterComing).find { it.plant.id == action.offer.plant } ?: throw BoardChanged()
            if (!sections.allowsWaterReplies || waterOffer(due, data) != action.offer) throw BoardChanged()
            planWaterAnswer(due, action, day, store, data, role, ctx, language)
        }
        is BoardAction.UndoAnswer -> {
            if (!sections.allowsWaterReplies || day != action.ticket.day) throw BoardChanged()
            action.ticket.undo(store, ctx, role)
        }
        is BoardAction.Complete -> {
            val item = action.item
            if (targets.completions[item.row].orEmpty().none { it == item }) throw BoardChanged()
            item.write(store, ctx, day, role, data)
        }
        is BoardAction.Empty -> {
            if (action.pots.isEmpty() || action.pots.any { (plant, log) -> targets.pots[plant] != log }) throw BoardChanged()
            val ids = action.pots.values.toList()
            val logs = store.findMany(ctx.space, RecordKinds.careLogs.name, ids)
            PlantCareWrites(ctx, role, logs).markOuterPotEmptied(ids)
        }
        is BoardAction.Changed -> {
            if (action.last == day || action.id !in targets.changeWater || targets.changeWater[action.id] != action.last) throw BoardChanged()
            val batch = row(RecordKinds.propagations.name, action.id) ?: throw BoardChanged()
            listOf(PropagationCareWrites.log(batch, PropagationCareKind.ChangedWater, day, null, null, emptyList(), role, ctx))
        }
        is BoardAction.Delay -> {
            if (targets.later[action.row] != action.target) throw BoardChanged()
            val days = action.days
            if (days == null) {
                val skip = requireNotNull(action.target.skip)
                listOf(delay(skip.key, skip.until))
            } else {
                require(days in TodayButtonTargets.days)
                listOf(delay(action.target.key, day.plus(days, DateTimeUnit.DAY)))
            }
        }
        is BoardAction.UndoWaterDelay -> {
            if (!sections.allowsWaterReplies) throw BoardChanged()
            val held = data.putOffs.waterEnds(data, day)[action.key.substringAfter(':').substringBefore(':')]
            if (held != (action.key to action.until) ||
                !data.putOffs.hasWaterReceipt(action.key, action.until, action.stamp)) throw BoardChanged()
            listOf(delay(action.key, day))
        }
        is BoardAction.Reset -> {
            // Today offers this only on the welcome-back board, but a place's page offers it on any
            // day, so the day is not checked here: comparing the opened selection below keeps the write honest.
            val fresh = LostWatering.selection(data, action.place)
            val opened = action.opened.associateBy { it.id }
            if (fresh.isEmpty() || fresh.map { it.id }.toSet() != opened.keys ||
                fresh.any { action.mode == LostMode.SinceLastWatering && it.last != opened.getValue(it.id).last }) throw BoardChanged()
            val stored = store.findMany(ctx.space, RecordKinds.plants.name, opened.keys).associateBy { it.key.id }
            try {
                fresh.mapNotNull {
                    LostWatering.plan(opened.getValue(it.id), it, stored[it.id] ?: throw BoardChanged(), action.mode, action.from, ctx)
                }
            } catch (_: AskFirst) {
                // One bulk choice, never overwrite a conflicting wateringSince for just part of it.
                throw BoardChanged()
            }
        }
    }
    return writes
}
