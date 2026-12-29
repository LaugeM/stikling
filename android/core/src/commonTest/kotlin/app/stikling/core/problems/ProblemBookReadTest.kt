package app.stikling.core.problems

import app.stikling.core.model.PestCaseStatus
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProblemBookReadTest {
    @Test
    fun aProblemRemovedBetweenReadsDoesNotBreakTheOpenBook() = runTest {
        val fixture = TodayStore(Json.parseToJsonElement("""
            {"problems":[{"id":"abcdef00-1234-4567-89ab-000000000001","note":"Saved earlier"}]}
        """).jsonObject)
        val store = object : RecordStore by fixture {
            var problemReads = 0

            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                if (kind == "problems" && ++problemReads > 1) return emptyList()
                fixture.reads.remove(kind)
                return fixture.list(space, kind)
            }
        }
        val reader = ProblemReader(store, fixture.space, fixture.person, TimeZone.UTC)
        val day = LocalDate(2026, 12, 21)

        assertEquals("Saved earlier", reader.load(day, "da").problems.single().note)
        assertEquals(emptyList(), reader.load(day, "da").problems)
    }

    @Test
    fun theBookKeepsTheLastSpellingOfAnImportedNoteAndUpdate() = runTest {
        val data = Json.parseToJsonElement("""
            {"problems":[{"id":"abcdef00-1234-4567-89ab-000000000001","note":"Earlier","Note":"Checked again"}],
             "problemUpdates":[{"id":"abcdef00-1234-4567-89ab-000000000002",
               "problemId":"abcdef00-1234-4567-89ab-000000000001","NOTE":"No new spots","DID":["MovedIt"]}]}
        """).jsonObject
        val problem = book(data).problems.single()
        assertEquals("Checked again", problem.note)
        assertEquals("No new spots", problem.updates.single().note)
        assertEquals(listOf("MovedIt"), problem.updates.single().did)
    }

    @Test
    fun typedFieldsAndNumbersAreReadInAnyLetterCase() = runTest {
        val book = book(Json.parseToJsonElement("""
            {"problems":[{"id":"abcdef00-1234-4567-89ab-000000000001","ClosedOn":"2026-12-10"}],
             "problemUpdates":[{"id":"abcdef00-1234-4567-89ab-000000000002",
               "ProblemId":"ABCDEF00-1234-4567-89AB-000000000001","OccurredOn":"2026-12-09"}],
             "treatmentRecipes":[{"id":"abcdef00-1234-4567-89ab-000000000003","name":"Soap","DaysBeforeEating":3,
               "ingredients":[{"name":"Soap","Amount":5,"PER":2}]}],
             "pestCases":[{"id":"abcdef00-1234-4567-89ab-000000000004","pest":"Thrips",
               "StartedOn":"2026-12-01","Status":"Resolved"}],
             "pestTreatments":[{"id":"abcdef00-1234-4567-89ab-000000000005",
               "CaseId":"abcdef00-1234-4567-89ab-000000000004","OccurredOn":"2026-12-02",
               "IsRelease":true,"NewTrap":true}]}
        """).jsonObject)

        val problem = book.problems.single()
        assertFalse(problem.isOpen)
        assertEquals(LocalDate(2026, 12, 9), problem.updates.single().occurredOn)
        val recipe = book.recipes.single()
        assertEquals(3, recipe.daysBeforeEating)
        assertEquals("5" to "2", recipe.ingredients.single().let { it.amount to it.per })
        val case = book.cases.single()
        assertEquals(PestCaseStatus.Resolved, case.view.case.status)
        val treatment = case.treatments.single()
        assertTrue(treatment.isRelease && treatment.newTrap)
    }

    @Test
    fun checklistLinksDistinguishAnEmptyListFromATreatmentWithoutTicks() = runTest {
        val caseId = "abcdef00-1234-4567-89ab-000000000001"
        val plant = "abcdef00-1234-4567-89ab-000000000008"
        val rows = book(Json.parseToJsonElement("""
            {"pestCases":[{"id":"$caseId","pest":"Other","startedOn":"2026-12-01"}],
             "pestTreatments":[
                {"id":"abcdef00-1234-4567-89ab-000000000002","caseId":"$caseId","occurredOn":"2026-12-02"},
                {"id":"abcdef00-1234-4567-89ab-000000000003","caseId":"$caseId","occurredOn":"2026-12-03","treatedPlantIds":[]},
                {"id":"abcdef00-1234-4567-89ab-000000000004","caseId":"$caseId","occurredOn":"2026-12-04",
                 "treatedPlantIds":[],"TreatedPlantIds":["${plant.uppercase()}"]}]}
        """).jsonObject).cases.single().treatments.associateBy { it.treatment.occurredOn.day }
        assertEquals(null, rows.getValue(2).treatedPlantIds)
        assertEquals(emptyList(), rows.getValue(3).treatedPlantIds)
        assertEquals(listOf(plant), rows.getValue(4).treatedPlantIds)
    }

    private suspend fun book(data: JsonObject): ProblemBook {
        val fixture = TodayStore(data)
        val store = object : RecordStore by fixture {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                // Both Today and the detail view read these same rows.
                fixture.reads.remove(kind)
                return fixture.list(space, kind)
            }
        }
        return ProblemReader(store, fixture.space, fixture.person, TimeZone.UTC).load(LocalDate(2026, 12, 21), "da")
    }
}
