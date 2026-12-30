package app.stikling.core.problems

import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.Plant
import app.stikling.core.model.ProblemSign
import app.stikling.core.today.CloseOutcome
import app.stikling.core.today.UpdateAction
import kotlinx.datetime.LocalDate

/** A previous outcome, not advice about this plant. All rows come from the same loaded collection. */
data class EarlierProblem(
    val id: String, val plant: Plant, val closedOn: LocalDate, val shared: List<ProblemSign>,
    val did: List<UpdateAction>, val outcome: CloseOutcome,
)

/** ProblemService.PastOfSameKind and the five most recent rows shown on ProblemDetail. */
fun ProblemBook.earlierProblems(current: ProblemRead): List<EarlierProblem> {
    val signs = current.problem.knownSigns.filterNot { it == ProblemSign.Other }.distinct()
    if (signs.isEmpty()) return emptyList()
    return problems.mapNotNull { other ->
        if (other.id == current.id) return@mapNotNull null
        val plant = other.plant ?: return@mapNotNull null
        val closed = other.problem.closedOn ?: return@mapNotNull null
        val outcome = other.outcome?.let { DotNetEnum.parse(it, CloseOutcome.entries) } ?: return@mapNotNull null
        val shared = signs.filter { it in other.problem.knownSigns }
        if (shared.isEmpty()) return@mapNotNull null
        val did = other.updates.sortedWith(compareBy({ it.occurredOn }, { it.createdAt }, { it.id }))
            .flatMap { it.did }.mapNotNull { DotNetEnum.parse(it, UpdateAction.entries) }.distinct()
        EarlierProblem(other.id, plant, closed, shared, did, outcome)
    }.sortedWith(compareByDescending<EarlierProblem> { it.closedOn }.thenBy { it.id }).take(5)
}
