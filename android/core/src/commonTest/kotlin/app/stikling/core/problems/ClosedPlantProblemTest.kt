package app.stikling.core.problems

import app.stikling.core.model.ProblemSign
import app.stikling.core.plants.PlantQuery
import app.stikling.core.plants.PlantReader
import app.stikling.core.plants.page
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.CloseOutcome
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class ClosedPlantProblemTest {
    private val source = TodayStore(JsonObject(emptyMap()))
    private val here = source.space
    private val away = RecordSpace(RecordOwner.Collection, "second-synthetic")
    private val today = LocalDate(2026, 12, 31)
    private val records = mutableListOf<RawRecord>()
    private val store = object : RecordStore by source {
        override suspend fun list(space: RecordSpace, kind: String) =
            records.filter { it.key.space == space && it.key.kind == kind }.sortedBy { it.key.id }
        override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
            list(space, kind).filter { it.key.id in ids }
        override suspend fun find(key: RecordKey) = records.singleOrNull { it.key == key }
    }
    private fun id(n: Int) = "abcd0000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun put(kind: String, n: Int, fields: String, space: RecordSpace = here) {
        records += RawRecord.read(space, kind, """{"id":"${id(n)}",$fields}""")
    }
    private suspend fun profile(space: RecordSpace = here, role: CollectionRole = CollectionRole.Viewer, language: String = "en") =
        assertNotNull(PlantReader(store, space, TimeZone.UTC).page(id(1), language, null, role, today))

    @Test fun profileSeparatesOpenAndClosedAndOrdersByTheRightDatesForEveryRole() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        fun problem(n: Int, start: String, extra: String) =
            put("problems", n, """"subjectId":"${id(1)}","startedOn":"2026-12-$start",$extra""")
        problem(10, "02", """"closedOn":"2026-12-17","ClosedOn":null,"reopenedOn":"2026-12-20"""")
        problem(11, "10", """"closedOn":null""")
        problem(12, "04", """"closedOn":"2026-12-18"""")
        problem(13, "16", """"closedOn":"2026-12-18"""")
        problem(14, "12", """"closedOn":"2026-12-17"""")
        problem(15, "13", """"closedOn":"2026-12-22","DeletedAt":"2026-12-29T12:00:00Z"""")
        problem(16, "14", """"closedOn":"2026-12-23","SubjectId":"${id(2)}"""")
        for (role in CollectionRole.entries) for (language in listOf("da", "en")) {
            val page = profile(role = role, language = language)
            assertEquals(listOf(id(11), id(10)), page.problems.map { it.id })
            assertEquals(listOf(id(13), id(12), id(14)), page.closedProblems.map { it.id })
            assertEquals(listOf(2, 14, 5), page.closedProblems.map { it.daysLasted })
        }
    }

    @Test fun plantListProblemFilterLeavesOutPlantsWithOnlyClosedOrDeletedProblems() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        put("plants", 2, """"nickname":"Mint"""")
        put("problems", 21, """"subjectId":"${id(1)}","closedOn":"2026-12-03"""")
        put("problems", 22, """"subjectId":"${id(1)}","deletedAt":"2026-12-30T00:00:00Z"""")
        put("problems", 23, """"subjectId":"${id(2)}","closedOn":null""")
        val list = PlantReader(store, here, TimeZone.UTC).load("en", today)
        assertEquals(listOf(id(2)), list.filter(PlantQuery(problem = true)).map { it.plant.id })
        assertEquals(listOf(id(21)), profile().closedProblems.map { it.id })
    }

    @Test fun previousProblemsBelongToThisProfileEvenWhenItsPlantIsNoLongerHere() = runTest {
        put("plants", 1, """"nickname":"Sold fern","status":"Sold"""")
        put("plants", 1, """"nickname":"Different fern"""", space = away)
        put("problems", 20, """"SubjectId":"${id(1).uppercase()}","startedOn":"2026-12-01","closedOn":"2026-12-03"""")
        assertEquals(listOf(id(20)), profile().closedProblems.map { it.id })
        assertEquals(emptyList(), profile(away).closedProblems)
    }

    @Test fun profileAndDetailAgreeOnUnknownAndImportedOutcomeWithoutLosingTheProblem() = runTest {
        put("plants", 1, """"nickname":"Fern"""")
        val expected = listOf(
            """"GotBetter"""" to CloseOutcome.GotBetter, """" 1 """" to CloseOutcome.WentAway,
            "1" to null, """"future"""" to null, "null" to null, "{}" to null, """"gotbetter"""" to null,
        )
        expected.forEachIndexed { index, (token, _) ->
            put("problems", 30 + index, """"subjectId":"${id(1)}","startedOn":"2026-12-12","closedOn":"2026-12-11",
                "signs":["FutureSign","YellowLeaves"],"outcome":"Died","Outcome":$token""")
        }
        val rows = profile().closedProblems.associateBy { it.id }
        val details = ProblemReader(store, here, source.person, TimeZone.UTC).load(today, "en").problems.associateBy { it.id }
        expected.forEachIndexed { index, (_, outcome) ->
            val row = rows.getValue(id(30 + index))
            assertEquals(listOf(ProblemSign.YellowLeaves), row.signs)
            assertEquals(0, row.daysLasted)
            assertEquals(outcome, row.outcome)
            assertEquals(outcome?.name, details.getValue(row.id).outcome)
        }
    }
}
