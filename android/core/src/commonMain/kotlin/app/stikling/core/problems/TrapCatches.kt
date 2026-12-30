package app.stikling.core.problems

import app.stikling.core.model.PestCase
import app.stikling.core.model.PestTreatment
import app.stikling.core.model.PestTreatmentKind
import kotlin.math.roundToInt
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/** What one count of a sticky trap added since the last time, TrapCatch.cs. */
data class TrapCatch(val on: LocalDate, val caught: Int, val days: Int) {
    /** The catch as a weekly rate, so counts with different gaps can be compared. Null with no days to spread it over. */
    val perWeek: Double? get() = if (days > 0) caught * 7.0 / days else null

    /** [perWeek] in whole ones, with a half to the even number as the web rounds it. */
    val wholePerWeek: Int? get() = perWeek?.let { kotlin.math.round(it).roundToInt() }
}

/**
 * What each trap count on [case] caught, oldest first, PestService.Catches. A count is everything on the trap, so what is new
 * is the count less what was on it last time, or all of it after a new trap. A count lower than the last one means the trap
 * was swapped without saying so, and the whole count is new. [newTrap] says whether a new trap went up with the count.
 */
fun trapCatches(case: PestCase, treatments: List<PestTreatment>, newTrap: (PestTreatment) -> Boolean): List<TrapCatch> {
    val catches = mutableListOf<TrapCatch>()
    var since = case.startedOn
    var before = 0
    // Newest first and then turned around, so that counts with the same day and time come in the web's order
    val counts = treatments
        .filter { !it.isDeleted && it.caseId == case.id && it.kind == PestTreatmentKind.TrapCount }
        .sortedWith(compareByDescending<PestTreatment> { it.occurredOn }.thenByDescending { it.createdAt })
        .asReversed()
    for (count in counts) {
        count.onTrap?.let { total ->
            val caught = if (total >= before) total - before else total
            catches += TrapCatch(count.occurredOn, caught, maxOf(0, since.daysUntil(count.occurredOn)))
            before = total
        }
        if (newTrap(count)) before = 0
        since = count.occurredOn
    }
    return catches
}

val CaseRead.trapCatches: List<TrapCatch>
    get() {
        val fresh = treatments.filter { it.newTrap }.map { it.treatment.id }.toSet()
        return trapCatches(view.case, treatments.map { it.treatment }) { it.id in fresh }
    }
