package app.stikling.core.problems

import app.stikling.core.model.ProblemSign
import app.stikling.core.today.CloseOutcome
import app.stikling.core.today.TodayStore
import app.stikling.core.today.UpdateAction
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EarlierProblemsTest {
    private fun id(n: Int) = "abcd1234-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private fun problem(n: Int, plant: Int = 1, signs: String = "\"YellowLeaves\"", end: Int? = 10,
                        outcome: String = "\"GotBetter\"", removed: Boolean = false) =
        """{"id":"${id(n)}","subjectId":"${id(plant)}","startedOn":"2026-03-01","signs":[$signs],
           "closedOn":${end?.let { "\"2026-03-${it.toString().padStart(2, '0')}\"" } ?: "null"},"outcome":$outcome,
           "deletedAt":${if (removed) "\"2026-03-20T08:00:00Z\"" else "null"}}"""

    private fun update(n: Int, problem: Int, day: Int, time: Int, did: String, removed: Boolean = false) =
        """{"id":"${id(n)}","problemId":"${id(problem)}","occurredOn":"2026-03-${day}","createdAt":"2026-03-12T${time}:00:00Z",
           "did":[$did],"deletedAt":${if (removed) "\"2026-03-20T08:00:00Z\"" else "null"}}"""

    private suspend fun book(problems: List<String>, updates: List<String> = emptyList()): ProblemBook {
        val store = TodayStore(Json.parseToJsonElement("""
            {"plants":[{"id":"${id(1)}","nickname":"Fern"},{"id":"${id(2)}","nickname":"Fig"},
                       {"id":"${id(3)}","nickname":"Gone","deletedAt":"2026-03-20T08:00:00Z"}],
             "problems":[${problems.joinToString()}],"problemUpdates":[${updates.joinToString()}]}
        """).jsonObject)
        return ProblemReader(store, store.space, store.person, TimeZone.UTC).load(LocalDate(2026, 3, 25), "da")
    }

    @Test
    fun onlyFinishedOutcomesOnExistingPlantsWithASpecificSharedSignCount() = runTest {
        val rows = book(listOf(
            problem(10, signs = "\"Other\",\"Spots\",\"0\",\"Spots\""), // closed current is also excluded
            problem(11, signs = "\"YellowLeaves\",\"Other\",\"Spots\"", end = 12),
            problem(12, plant = 2, signs = "\"Spots\"", end = 18, outcome = "\"1\""),
            problem(13, end = null), problem(14, signs = "\"Other\""), problem(15, plant = 3),
            problem(16, outcome = "\"Unknown outcome\""), problem(17, removed = true), problem(18, plant = 4),
            problem(19, outcome = "1"), // only stored strings go through the tolerant outcome converter
        ), listOf(update(100, 11, 12, 12, "\"WateredLess\",\"MovedIt\""),
            update(101, 11, 11, 11, "\"1\",\"Unknown action\""), update(102, 11, 12, 10, "\"Repotted\""),
            update(103, 11, 10, 10, "\"MoreLight\"", removed = true)))
        val past = rows.earlierProblems(rows.problems.single { it.id == id(10) })
        assertEquals(listOf(id(12), id(11)), past.map { it.id })
        assertEquals(CloseOutcome.WentAway, past.first().outcome)
        assertEquals(listOf(ProblemSign.Spots, ProblemSign.YellowLeaves), past.last().shared)
        assertEquals(listOf(UpdateAction.MovedIt, UpdateAction.Repotted, UpdateAction.WateredLess), past.last().did)
    }

    @Test
    fun showsTheFiveMostRecentlyClosedAndNeverMatchesOnlySomethingElse() = runTest {
        val rows = book((10..16).map { problem(it, end = it) } + listOf(problem(21, end = null),
            problem(22, signs = "\"Other\",\"Unknown\"", end = null)))
        assertEquals((16 downTo 12).map(::id), rows.earlierProblems(rows.problems.single { it.id == id(21) }).map { it.id })
        assertTrue(rows.earlierProblems(rows.problems.single { it.id == id(22) }).isEmpty())
    }
}
