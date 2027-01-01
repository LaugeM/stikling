package app.stikling.core.problems

import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.Problem
import app.stikling.core.model.ProblemSign
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.today.CloseOutcome
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One row on the plant's profile; an unfamiliar outcome does not hide the rest of its history. */
data class ClosedPlantProblem(
    val id: String, val signs: List<ProblemSign>, val startedOn: LocalDate, val closedOn: LocalDate,
    val outcome: CloseOutcome?,
) {
    val daysLasted get() = startedOn.daysUntil(closedOn).coerceAtLeast(0)
}

internal class ProfileProblems(val open: List<Problem>, val closed: List<ClosedPlantProblem>)

/** ProblemService.ForPlantAsync and PlantDetail.ReloadProblemsAsync, from the records of this plant only. */
internal fun profileProblems(records: List<RawRecord>, read: (JsonObject) -> Problem?): ProfileProblems {
    val open = mutableListOf<Problem>()
    val closed = mutableListOf<ClosedPlantProblem>()
    for (record in records) {
        val problem = read(record.data) ?: continue
        val day = problem.closedOn
        if (day == null) open += problem
        else closed += ClosedPlantProblem(problem.id, problem.knownSigns, problem.startedOn, day, record.data.closedOutcome())
    }
    return ProfileProblems(open.sortedByDescending { it.startedOn },
        closed.sortedWith(compareByDescending<ClosedPlantProblem> { it.closedOn }.thenByDescending { it.startedOn }))
}

/** The web's TolerantNullableEnumConverter accepts recognised enum strings, not JSON numbers. */
internal fun JsonObject.closedOutcome(): CloseOutcome? =
    (webField("outcome") as? JsonPrimitive)?.takeIf { it.isString }?.let { DotNetEnum.parse(it.content, CloseOutcome.entries) }
