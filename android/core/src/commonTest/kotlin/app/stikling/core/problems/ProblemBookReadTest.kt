package app.stikling.core.problems

import app.stikling.core.model.PestCaseStatus
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.CaseWrites
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
    fun aCaseHasItsPhotosWithTheNewestLineFirst() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        fun line(n: Int, plant: Int, day: Int, photos: List<Int>, treatment: Int? = null) =
            """{"id":"${id(n)}","subjectType":"Plant","subjectId":"${id(plant)}","kind":"Change","event":"Pest","pestCaseId":"${id(1)}",
               "pestTreatmentId":${treatment?.let { "\"${id(it)}\"" }},"occurredAt":"2026-12-${day}T10:00:00+00:00",
               "createdAt":"2026-12-${day}T10:00:00+00:00","photoIds":[${photos.joinToString(",") { "\"${id(it)}\"" }}]}"""
        val fixture = TodayStore(Json.parseToJsonElement("""
            {"plants":[{"id":"${id(10)}","nickname":"Fern"},{"id":"${id(11)}","nickname":"Fig","deletedAt":"2026-12-20T10:00:00+00:00"}],
             "pestCases":[{"id":"${id(1)}","pest":"Thrips","startedOn":"2026-12-01","status":"Active","scope":"Everywhere","intervalDays":7}],
             "photos":[{"id":"${id(30)}"},{"id":"${id(31)}"},{"id":"${id(33)}"},{"id":"${id(32)}","deletedAt":"2026-12-20T10:00:00+00:00"}],
             "timeline":[${line(20, 10, 10, listOf(30, 32))},${line(21, 10, 12, listOf(31, 30), treatment = 40)},${line(22, 11, 14, listOf(33))}]}
        """).jsonObject)

        val photos = ProblemReader(fixture, fixture.space, fixture.person, TimeZone.UTC).load(LocalDate(2026, 12, 21), "en").cases.single().photos

        // A photo that is gone and one of a plant that is gone are left out, and one on two lines is there once
        assertEquals(listOf(id(31) to id(40), id(30) to id(40)), photos.map { it.id to it.treatmentId })
        assertEquals(listOf(id(10), id(10)), photos.map { it.plant.id })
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

    @Test
    fun symptomCheckReadsTheSameCareFactsFromAnImportedPlant() = runTest {
        val named = "abcdef00-1234-4567-89ab-000000000001"
        val numeric = "abcdef00-1234-4567-89ab-000000000002"
        val book = book(Json.parseToJsonElement("""
            {"plants":[{"id":"$named","light":"Low","likesLight":"DirectSun","likesWater":"DryOut","likesHumidity":"High"},
                       {"id":"$numeric","light":0,"likesLight":"DirectSun","likesWater":"DryPartly","LikesWater":0,"likesHumidity":"2"}]}
        """).jsonObject)
        val expected = listOf(SymptomFactKind.DarkerThanItLikes, SymptomFactKind.LikesDryOut, SymptomFactKind.LikesHumidity)
        fun shown(id: String) = book.symptoms(id)!!.lines.map { it.kind }.filter { it in expected }
        assertEquals(expected, shown(named))
        assertEquals(expected, shown(numeric))
    }

    @Test
    fun aRestoredCaseWithEmptyListSlotsStillOpensWithItsPlantsAndNextStep() = runTest {
        val caseId = "abcdef00-1234-4567-89ab-000000000001"
        val plant = "abcdef00-1234-4567-89ab-000000000002"
        val step = "abcdef00-1234-4567-89ab-000000000003"
        val data = Json.parseToJsonElement("""
            {"plants":[{"id":"$plant","nickname":"Fig"}],
             "pestCases":[{"id":"$caseId","pest":"Other","startedOn":"2026-12-01",
               "scope":"PickedPlants","PlantIds":[null,"${plant.uppercase()}"],"FoundOnPlantIds":[null,"${plant.uppercase()}"],
               "PlanStartedOn":"2026-12-19","PlanSteps":[null,{"Id":"${step.uppercase()}","What":"Check the leaves"}]}]}
        """).jsonObject
        val case = book(data).cases.single()
        assertEquals(listOf(plant), case.view.plants.map { it.id })
        assertEquals(step, case.view.step?.id)
        assertEquals("Check the leaves", case.steps.single().what)
        val form = CaseWrites.form(case.stored, TimeZone.UTC)
        assertEquals(listOf(plant), form.plantIds)
        assertEquals(listOf(plant), form.foundOnPlantIds)
        val empty = JsonObject(case.stored + ("FoundOnPlantIds" to Json.parseToJsonElement("null")))
        assertEquals(emptyList(), CaseWrites.form(empty, TimeZone.UTC).foundOnPlantIds)
        val invalid = JsonObject(case.stored + ("PlanSteps" to Json.parseToJsonElement("[null,7]")))
        assertFailsWith<IllegalArgumentException> { CaseWrites.form(invalid, TimeZone.UTC) }
    }

    @Test
    fun aBrokenPlantIdIsNotAnEditableRestoredCase() = runTest {
        checkBadCaseList("PlantIds", """[null,"broken-id"]""")
    }

    @Test
    fun aBrokenSightingIdIsNotAnEditableRestoredCase() = runTest {
        checkBadCaseList("FoundOnPlantIds", """[null,"broken-id"]""")
    }

    @Test
    fun aRestoredStepWithAnInvalidExplicitIdDoesNotOpenForEditing() = runTest {
        checkBadCaseList("PlanSteps", """[null,{"Id":"broken-id","What":"Check"}]""")
    }

    private suspend fun checkBadCaseList(field: String, value: String) {
        val bad = "abcdef00-1234-4567-89ab-000000000001"
        val good = "abcdef00-1234-4567-89ab-000000000002"
        val row = Json.parseToJsonElement("""{"id":"$bad","scope":"PickedPlants","$field":$value}""").jsonObject
        assertFailsWith<IllegalArgumentException> { CaseWrites.form(row, TimeZone.UTC) }
        val book = book(Json.parseToJsonElement("""{"pestCases":[$row,{"id":"$good"}]}""").jsonObject)
        assertEquals(listOf(good), book.cases.map { it.id })
    }

    @Test
    fun aProblemWithEmptySlotsBetweenItsSignsStillShowsItsHistory() = runTest {
        val plant = "abcdef00-1234-4567-89ab-000000000001"
        val problem = "abcdef00-1234-4567-89ab-000000000002"
        val update = "abcdef00-1234-4567-89ab-000000000003"
        val rows = book(Json.parseToJsonElement("""
            {"plants":[{"id":"$plant","nickname":"Fig"}],
             "problems":[{"id":"$problem","subjectId":"$plant","startedOn":"2026-12-01",
               "Signs":[null,"Spots","LaterSign"],"note":"Found on the lower leaf"}],
             "problemUpdates":[{"id":"$update","problemId":"$problem","occurredOn":"2026-12-02","note":"Still visible"}]}
        """).jsonObject).problems
        val shown = rows.single()
        assertEquals(listOf("Spots", "LaterSign"), shown.problem.signs)
        assertEquals(listOf("Spots"), shown.problem.knownSigns.map { it.name })
        assertEquals("Still visible", shown.updates.single().note)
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
