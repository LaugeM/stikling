package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlinx.datetime.*

data class PestCaseView(
    val case: PestCase, val room: String?, val plants: List<Plant>, val last: PestTreatment?,
    val nextDue: LocalDate?, val daysUntilDue: Int?, val cleanDays: Int?, val cleanTarget: Int,
    val readyToResolve: Boolean, val step: PlanStep?, val stepNumber: Int, val stepCount: Int,
    val planDoneOn: LocalDate?, val planDone: Boolean, val round: Int, val eatingWaitUntil: LocalDate?,
) {
    val isCheck get() = case.status == PestCaseStatus.Monitoring
    val isDue get() = daysUntilDue != null && daysUntilDue <= 0
}

/** The wait from this particular treatment's label, as in PestTreatment.EatingWaitUntil. */
val PestTreatment.eatingWaitUntil: LocalDate?
    get() = daysBeforeEating?.takeIf { it > 0 && kind == PestTreatmentKind.Treated && !skipped }
        ?.let { occurredOn.plusDays(it) }

private class PlanProgress(val case: PestCase, treatments: List<PestTreatment>) {
    private val steps = case.planSteps
    private val completed = treatments.filter { it.planStepId != null }
        .groupBy { maxOf(1, it.planRound) to it.planStepId }.mapValues { (_, rows) -> rows.maxOf { it.occurredOn } }
    private val repeat = case.planRepeatAfterDays?.takeIf { it > 0 }
    val round: Int
    val index: Int
    val step: PlanStep?
    val doneOn: LocalDate?

    init {
        var current = 1
        if (repeat != null && steps.isNotEmpty()) {
            while (steps.all { completed[current to it.id] != null }) current++
        }
        round = current
        index = if (case.planRunning) steps.indexOfFirst { completed[round to it.id] == null } else -1
        step = steps.getOrNull(index)
        doneOn = if (case.planRunning && repeat == null && steps.isNotEmpty() && index < 0) {
            completed[1 to steps.last().id]?.plusDays(case.intervalDays)
        } else null
    }

    fun dueOn(putOffs: PutOffs): LocalDate? {
        val next = step ?: return null
        putOffs.endedOn(PutOffs.planStep(case.id, next.id, round))?.let { return it }
        return when {
            index > 0 -> completed[round to steps[index - 1].id]?.plusDays(next.daysAfter)
            round == 1 -> case.planStartedOn?.plusDays(next.daysAfter)
            else -> completed[(round - 1) to steps.last().id]?.plusDays(repeat!!)
        }
    }
}

object PestService {
    /** Same progress as the case page, read again when acting on a step another device may have finished. */
    fun isCurrentStep(case: PestCase, treatments: List<PestTreatment>, stepId: String, round: Int): Boolean {
        if (case.isDeleted || !case.planRunning) return false
        val progress = PlanProgress(case, treatments.filter { !it.isDeleted && it.caseId == case.id })
        return progress.round == round && progress.step?.id.equals(stepId, ignoreCase = true)
    }

    /** A plan that doesn't repeat was started, and every step has a treatment or a skip. */
    internal fun planFinished(case: PestCase, treatments: List<PestTreatment>): Boolean {
        if ((case.planRepeatAfterDays ?: 0) > 0 || case.planStartedOn == null || case.planSteps.isEmpty()) return false
        val done = treatments.filter { !it.isDeleted && it.caseId == case.id && maxOf(1, it.planRound) == 1 }
            .mapNotNull { it.planStepId }.toSet()
        return case.planSteps.all { it.id in done }
    }

    fun covers(case: PestCase, plant: Plant, places: Places) =
        plant.id in case.foundOnPlantIds || when (case.scope) {
            PestScope.Everywhere -> true
            PestScope.Room -> places.isIn(plant.placeId, case.placeId)
            PestScope.PickedPlants -> plant.id in case.plantIds
        }

    /**
     * When the plant was last looked over for pests: its own checks, and checks and trap counts on any case that covers
     * it now. Treatments don't count. Null when never.
     */
    fun lastChecked(plant: Plant, cases: List<PestCase>, treatments: List<PestTreatment>, places: Places): LocalDate? {
        val covering = cases.filter { !it.isDeleted && covers(it, plant, places) }.mapTo(HashSet()) { it.id }
        return treatments.filter {
            val check = it.kind == PestTreatmentKind.Checked
            !it.isDeleted && (check && it.plantId == plant.id ||
                it.caseId in covering && (check || it.kind == PestTreatmentKind.TrapCount && it.onTrap != null))
        }.maxOfOrNull { it.occurredOn }
    }

    /** The open cases, or every case when [closed] is asked for. A closed case has no next date. */
    fun describe(data: TodayData, day: LocalDate, language: String, closed: Boolean = false): List<PestCaseView> {
        val treatments = data.pestTreatments.filterNot { it.isDeleted }
            .sortedWith(compareByDescending<PestTreatment> { it.occurredOn }.thenByDescending { it.createdAt })
            .groupBy { it.caseId }
        val target = maxOf(1, data.settings.cleanWeeks ?: 4) * 7
        return data.pestCases.filter { !it.isDeleted && (closed || it.isOpen) }
            .sortedWith(compareByDescending<PestCase> { it.startedOn }.thenByDescending { it.createdAt })
            .map { case ->
                val rows = treatments[case.id].orEmpty()
                val plan = PlanProgress(case, rows)
                val monitoring = case.status == PestCaseStatus.Monitoring
                val last = rows.firstOrNull {
                    !it.skipped && (it.kind != PestTreatmentKind.TrapCount || monitoring && it.onTrap != null)
                }
                val next = when {
                    !case.isOpen -> null
                    case.planRunning && case.planSteps.isNotEmpty() -> plan.dueOn(data.putOffs)
                    monitoring -> (last?.occurredOn ?: case.startedOn).plusDays(7)
                    last == null -> case.startedOn
                    else -> last.nextDueOn ?: last.occurredOn.plusDays(case.intervalDays)
                }
                val treated = rows.filter { !it.skipped && it.kind == PestTreatmentKind.Treated }
                val since = if (monitoring) maxOf(
                    treated.firstOrNull()?.occurredOn ?: case.startedOn, case.treatingAgainOn ?: MIN_DAY,
                ) else null
                val cleanDays = since?.daysUntil(day)
                val ready = since != null && cleanDays != null && cleanDays >= target && rows.any {
                    (it.kind == PestTreatmentKind.Checked || it.kind == PestTreatmentKind.TrapCount && it.onTrap != null) &&
                        it.occurredOn >= since && it.occurredOn in day.plusDays(-6)..day
                }
                val plants = data.activePlants.filter { covers(case, it, data.places) }.sortedBy { it.sortName(language) }
                val wait = if (plants.any { it.eatsIt }) treated.mapNotNull { it.eatingWaitUntil }.maxOrNull() else null
                PestCaseView(
                    case, if (case.scope == PestScope.Room) data.places.nameOf(case.placeId) else null,
                    plants, last, next, next?.let { day.daysUntil(it) }, cleanDays, target, ready, plan.step,
                    plan.index + 1, if (case.planStartedOn == null) 0 else case.planSteps.size,
                    plan.doneOn, plan.doneOn != null && plan.doneOn <= day, plan.round, wait,
                )
            }
    }
}
