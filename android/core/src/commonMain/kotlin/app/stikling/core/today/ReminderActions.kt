package app.stikling.core.today

import app.stikling.core.model.Plant
import app.stikling.core.plantform.PlantActionWrites
import app.stikling.core.plantform.PlantLookups
import app.stikling.core.propagations.PropagationOutcomes
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

enum class ReminderChoice { Resolve, Watch, KeepTreating, ClearPlant, ClearCutting, LeaveQuarantine, StillWaiting, Dormant }

/** [details] identify the occurrence that was displayed, not just the plant or case. */
data class ReminderAction(val row: String, val id: String, val choice: ReminderChoice, val details: List<String?>)

internal fun reminderActions(s: TodaySections): Map<String, List<ReminderAction>> {
    val items = mutableListOf<ReminderAction>()
    fun add(section: String, id: String, choice: ReminderChoice, vararg details: String?) {
        items += ReminderAction("$section:$id", id, choice, details.toList())
    }
    s.readyNow.forEach { add("ready", it.case.id, ReminderChoice.Resolve, it.case.updatedAt.toString(), it.last?.id) }
    s.planDoneNow.forEach {
        for (choice in listOf(ReminderChoice.Watch, ReminderChoice.KeepTreating))
            add("planDone", it.case.id, choice, it.case.updatedAt.toString(), it.case.planStartedOn?.toString(), it.case.planId,
                it.planDoneOn?.toString(), it.last?.id)
    }
    s.flaggedNow.forEach {
        val choice = if (it.subject is Plant) ReminderChoice.ClearPlant else ReminderChoice.ClearCutting
        items += ReminderAction("attention:" + s.flagRowId(it), it.subject.id, choice,
            listOf(it.attention.since.toString(), it.attention.reason, it.from?.text))
    }
    s.quarantineNow.forEach { add("quarantine", it.id, ReminderChoice.LeaveQuarantine, it.quarantinedSince?.toString(), it.quarantineDays?.toString()) }
    s.transitionNow.forEach { add("semiHydro", it.id, ReminderChoice.StillWaiting, it.transitionLastNews?.toString()) }
    s.restNow.forEach { add("dormant", it.plant.id, ReminderChoice.Dormant, it.windowStart.toString()) }
    return items.groupBy { it.row }
}

internal suspend fun ReminderAction.write(store: RecordStore, ctx: WriteContext, day: LocalDate,
    role: CollectionRole, data: TodayData): List<RecordWrite> {
    require(role == CollectionRole.Editor)
    suspend fun row(kind: String) = store.find(RecordKey(ctx.space, kind, id)) ?: throw BoardChanged()
    val lookups = PlantLookups(data.places, data.lights)
    return when (choice) {
        ReminderChoice.Resolve -> listOf(CaseWrites.resolve(row("pestCases"), ctx, role))
        ReminderChoice.Watch -> listOf(CaseWrites.startWatching(row("pestCases"), ctx, role, store.list(ctx.space, "pestTreatments")))
        ReminderChoice.KeepTreating -> listOf(CaseWrites.stopPlan(row("pestCases"), ctx, role))
        ReminderChoice.ClearPlant -> PlantActionWrites.setAttention(row("plants"), null, null, role, ctx)
        ReminderChoice.ClearCutting -> PropagationOutcomes(ctx, role).setAttention(row("propagations"), null)
        ReminderChoice.LeaveQuarantine -> {
            val plant = row("plants")
            val changes = PlantActionWrites.setQuarantine(plant, null, null, lookups, role, ctx)
            if (changes.isEmpty()) throw BoardChanged()
            // The clean check and the quarantine change are one local transaction.
            listOf(CaseWrites.checkPlant(plant, ctx, role, day, null)) + changes
        }
        ReminderChoice.StillWaiting -> {
            val key = PutOffs.transition(id, LocalDate.parse(checkNotNull(details.first())))
            val stored = store.find(RecordKey(ctx.space, "putOffs", PutOffs.id(key)))
            listOf(RoundWrites.putOff(key, day.plus(14, DateTimeUnit.DAY), stored, ctx))
        }
        ReminderChoice.Dormant -> PlantActionWrites.setDormant(row("plants"), day, lookups, role, ctx)
    }
}
