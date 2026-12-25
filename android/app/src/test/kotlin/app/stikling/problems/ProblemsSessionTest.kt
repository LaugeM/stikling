package app.stikling.problems

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.model.Pest
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.model.PestScope
import app.stikling.core.model.PestTreatmentKind
import app.stikling.core.model.ProblemSign
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.CaseForm
import app.stikling.core.today.CaseWrites
import app.stikling.core.today.CloseOutcome
import app.stikling.core.today.UpdateAction
import app.stikling.core.today.UpdateTrend
import app.stikling.problems.ProblemRecords.collection
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The writes of the pest and problem screens against the in-memory store. Today is Thursday 17 December 2026. */
class ProblemsSessionTest {
    private val space = MainSpaces.collection
    private val store = MemoryRecordStore()
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }
    private var made = 0
    private var saves = 0

    @Before
    fun seed() = runBlocking { store.collection() }

    private fun session(
        over: RecordStore = store, active: ActiveRecords = ActiveRecords(), isCurrent: () -> Boolean = { true },
    ) = ProblemsSession(over, active, clock, TimeZone.UTC, "en", isCurrent, { saves++ }, { id(9000 + ++made) })

    private suspend fun data(kind: String, id: String): JsonObject =
        store.find(RecordKey(space, kind, id))!!.data

    private suspend fun all(kind: String) = store.list(space, kind).map { it.data }

    private suspend fun queued() = store.pending(space, RecordKinds.all.map { it.name }.toSet(), 500, null)
        .map { it.key.kind to it.key.id }.toSet()

    private fun JsonObject.text(name: String) = get(name)?.takeUnless { it is JsonNull }?.jsonPrimitive?.content
    private fun JsonObject.list(name: String) = get(name)!!.jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun aNewCaseIsSavedWithWhatTheFormSaidAndItsIdComesBack() = runBlocking {
        val form = CaseForm(
            pest = Pest.Mealybugs, startedOn = day(-1), status = PestCaseStatus.Active, resolvedOn = null,
            scope = PestScope.Room, placeId = ProblemRecords.room, plantIds = emptyList(),
            foundOnPlantIds = listOf(ProblemRecords.fig), intervalDays = 7, notes = "In the leaf joints",
        )

        val made = session().openCase(form, null)

        val saved = data("pestCases", made)
        assertEquals("Mealybugs", saved.text("pest"))
        assertEquals(day(-1).toString(), saved.text("startedOn"))
        assertEquals("Active", saved.text("status"))
        assertEquals("Room", saved.text("scope"))
        assertEquals(ProblemRecords.room, saved.text("placeId"))
        assertEquals(listOf(ProblemRecords.fig), saved.list("foundOnPlantIds"))
        assertEquals("7", saved.text("intervalDays"))
        assertEquals("In the leaf joints", saved.text("notes"))
        assertTrue("pestCases" to made in queued())
        assertTrue(saves > 0)
    }

    @Test
    fun aNewProblemIsSavedWithALineOnThePlantsHistory() = runBlocking {
        val made = session().openProblem(
            ProblemRecords.fig, listOf(ProblemSign.Spots, ProblemSign.Drooping), day(-2), "Brown dots", day(5),
        )

        val saved = data("problems", made)
        assertEquals(ProblemRecords.fig, saved.text("subjectId"))
        assertEquals(day(-2).toString(), saved.text("startedOn"))
        assertEquals(listOf("Spots", "Drooping"), saved.list("signs"))
        assertEquals("Brown dots", saved.text("note"))
        assertEquals(day(5).toString(), saved.text("lookAgainOn"))
        val line = all("timeline").single()
        assertEquals(ProblemRecords.fig, line.text("subjectId"))
        assertEquals("Problem", line.text("event"))
        assertEquals("Something's wrong: spots on leaves, drooping\nBrown dots", line.text("text"))
    }

    @Test
    fun aTreatmentAnUpdateAndAnEndingAreSavedAndUnknownFieldsStay() = runBlocking {
        val session = session()

        session.treat(
            ProblemRecords.thrips,
            TreatInput(PestTreatmentKind.Treated, day(0), what = "Soap spray", note = "Both sides", nextDue = day(4)),
        )
        session.addUpdate(
            ProblemRecords.yellow, day(0), UpdateTrend.Worse, listOf(UpdateAction.MovedIt), "Spreading", day(3),
        )
        session.close(ProblemRecords.yellow, day(0), CloseOutcome.GotBetter)
        session.resolve(ProblemRecords.thrips)

        val treatment = all("pestTreatments").single()
        assertEquals(ProblemRecords.thrips, treatment.text("caseId"))
        assertEquals("Soap spray", treatment.text("what"))
        assertEquals(day(4).toString(), treatment.text("nextDueOn"))
        val update = all("problemUpdates").single()
        assertEquals("Worse", update.text("trend"))
        assertEquals(listOf("MovedIt"), update.list("did"))
        val problem = data("problems", ProblemRecords.yellow)
        assertEquals("GotBetter", problem.text("outcome"))
        assertEquals(day(0).toString(), problem.text("closedOn"))
        assertEquals("true", problem.text("fromNewerVersion"))
        assertEquals("Two old leaves", problem.text("note"))
        val case = data("pestCases", ProblemRecords.thrips)
        assertEquals("Resolved", case.text("status"))
        assertEquals("true", case.text("fromNewerVersion"))
        assertEquals("On the new leaf", case.text("notes"))
    }

    @Test
    fun aPlanIsFollowedSkippedMovedAndStopped() = runBlocking {
        store.put(
            "treatmentPlans",
            """{"id":"${id(610)}","name":"Rounds","steps":[{"id":"${id(611)}","daysAfter":0,"what":"Spray"},{"id":"${id(612)}","daysAfter":5,"what":"Rinse"}]}""",
        )
        val session = session()

        session.followPlan(ProblemRecords.thrips, id(610), day(0))
        val first = session.load().cases.first { it.id == ProblemRecords.thrips }.steps.first().id
        session.moveStep(ProblemRecords.thrips, first, 1, day(2))
        val putOff = all("putOffs").single()
        assertEquals(day(2).toString(), putOff.text("until"))

        session.skip(ProblemRecords.thrips, first, 1)
        val skipped = all("pestTreatments").single()
        assertEquals("true", skipped.text("skipped"))
        assertEquals(first, skipped.text("planStepId"))

        session.stopPlan(ProblemRecords.thrips)
        assertEquals(day(0).toString(), data("pestCases", ProblemRecords.thrips).text("planStoppedOn"))
    }

    @Test
    fun aCaseIsEditedCountedMarkedAndDeleted() = runBlocking {
        val session = session()

        session.trapCount(ProblemRecords.thrips, day(0), 12, false, "By the window")
        val count = all("pestTreatments").single()
        assertEquals("12", count.text("onTrap"))
        session.removeTreatment(count.text("id")!!)
        assertTrue(all("pestTreatments").single().text("deletedAt") != null)

        session.seen(ProblemRecords.thrips, listOf(ProblemRecords.fig), listOf(ProblemRecords.fern))
        assertEquals(listOf(ProblemRecords.fig), data("pestCases", ProblemRecords.thrips).list("foundOnPlantIds"))

        session.editCase(
            data("pestCases", ProblemRecords.thrips).toString(),
            CaseForm(
                pest = Pest.Thrips, startedOn = day(-10), status = PestCaseStatus.Monitoring, resolvedOn = null,
                scope = PestScope.PickedPlants, placeId = null, plantIds = listOf(ProblemRecords.fern, ProblemRecords.fig),
                foundOnPlantIds = listOf(ProblemRecords.fig), intervalDays = 6, notes = "On the new leaf",
            ),
        )
        val edited = data("pestCases", ProblemRecords.thrips)
        assertEquals("Monitoring", edited.text("status"))
        assertEquals("6", edited.text("intervalDays"))
        assertEquals(listOf(ProblemRecords.fern, ProblemRecords.fig), edited.list("plantIds"))
        assertEquals("true", edited.text("fromNewerVersion"))

        session.close(ProblemRecords.yellow, day(0), CloseOutcome.WentAway)
        session.reopen(ProblemRecords.yellow)
        val problem = data("problems", ProblemRecords.yellow)
        assertEquals(null, problem.text("closedOn"))
        assertEquals(day(0).toString(), problem.text("reopenedOn"))

        session.deleteCase(ProblemRecords.thrips)
        assertTrue(data("pestCases", ProblemRecords.thrips).text("deletedAt") != null)
    }

    @Test
    fun aPlantsDeletionIsReadFromItsLastSpellingInACase() = runBlocking {
        val gone = id(3)
        store.put(
            "plants",
            """{"id":"${ProblemRecords.fern}","nickname":"Fern","deletedAt":"2026-12-01T10:00:00+00:00","DeletedAt":null}""",
            """{"id":"$gone","nickname":"Gone","deletedAt":null,"DeletedAt":"2026-12-01T10:00:00+00:00"}""",
        )
        val form = CaseForm(
            pest = Pest.Mealybugs, startedOn = day(-1), status = PestCaseStatus.Active, resolvedOn = null,
            scope = PestScope.PickedPlants, placeId = null, plantIds = listOf(ProblemRecords.fern, gone),
            foundOnPlantIds = listOf(ProblemRecords.fern, gone), intervalDays = 7, notes = "",
        )

        val made = session().openCase(form, null)

        assertEquals(listOf(ProblemRecords.fern), data("pestCases", made).list("foundOnPlantIds"))
    }

    @Test
    fun aViewerAndAHelperCanWriteNothingHere() = runBlocking {
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            val active = ActiveRecords(Login(null), id(98), id(99), role)
            val session = session(active = active)
            assertTrue(!session.canEdit)
            assertThrows(NotAllowedException::class.java) { runBlocking { session.resolve(ProblemRecords.thrips) } }
            assertThrows(NotAllowedException::class.java) {
                runBlocking {
                    session.openProblem(ProblemRecords.fig, listOf(ProblemSign.Spots), day(0), "", null)
                }
            }
        }
        assertEquals("Active", data("pestCases", ProblemRecords.thrips).text("status"))
        assertEquals(1, all("problems").size)
        assertEquals(0, saves)
    }

    @Test
    fun aChangeOfCollectionBeforeOrDuringAWriteSavesNothing() = runBlocking {
        val before = session(isCurrent = { false })
        assertThrows(NotAllowedException::class.java) { runBlocking { before.resolve(ProblemRecords.thrips) } }

        // The collection changes after the records are read and worked out, before they are saved
        var current = true
        val changing = object : RecordStore by store {
            override suspend fun find(key: RecordKey): RawRecord? = store.find(key).also { current = false }
        }
        val during = session(changing, isCurrent = { current })
        assertThrows(NotAllowedException::class.java) {
            runBlocking { during.openProblem(ProblemRecords.fig, listOf(ProblemSign.Spots), day(0), "", null) }
        }

        assertEquals("Active", data("pestCases", ProblemRecords.thrips).text("status"))
        assertEquals(1, all("problems").size)
        assertTrue(all("timeline").isEmpty())
        assertEquals(0, saves)
    }

    @Test
    fun aRecordThatIsGoneOrADatabaseThatFailsSavesNothing() = runBlocking {
        assertThrows(ProblemGoneException::class.java) { runBlocking { session().resolve(id(999)) } }

        val failing = object : RecordStore by store {
            override suspend fun saveLocal(records: List<RawRecord>): Unit = error("no room on the disk")
            override suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord = error("no room on the disk")
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                session(failing).openProblem(ProblemRecords.fig, listOf(ProblemSign.Spots), day(0), "", null)
            }
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { session(failing).resolve(ProblemRecords.thrips) }
        }
        assertEquals(1, all("problems").size)
        assertEquals(0, saves)
    }

    private val key = RecordKey(space, "pestCases", ProblemRecords.thrips)

    private suspend fun elsewhere(vararg fields: Pair<String, JsonElement>) {
        store.edit(key, fields.map { (name, value) -> JsonEdit.Set(listOf(JsonStep.Field(name)), value) })
    }

    @Test
    fun aCaseKeepsWhatAnotherDeviceChangedWhileItsFormWasOpen() = runBlocking {
        val opened = data("pestCases", ProblemRecords.thrips)
        val form = CaseWrites.form(opened, TimeZone.UTC)
        // The other device saw the pest on one more plant, which has a line in that plant's history already
        val both = JsonArray(listOf(ProblemRecords.fern, ProblemRecords.fig).map(::JsonPrimitive))
        elsewhere("notes" to JsonPrimitive("From elsewhere"), "plantIds" to both, "foundOnPlantIds" to both)
        val lines = all("timeline").size

        session().editCase(opened.toString(), form.copy(intervalDays = 9))

        val after = data("pestCases", ProblemRecords.thrips)
        assertEquals("9", after.text("intervalDays"))
        assertEquals("From elsewhere", after.text("notes"))
        assertEquals(listOf(ProblemRecords.fern, ProblemRecords.fig), after.list("foundOnPlantIds"))
        assertEquals("true", after.text("fromNewerVersion"))
        assertEquals(lines, all("timeline").size)
    }

    @Test
    fun aStatusChangedInBothPlacesIsAskedAboutTogetherWithItsDay() = runBlocking {
        val opened = data("pestCases", ProblemRecords.thrips)
        val form = CaseWrites.form(opened, TimeZone.UTC).copy(status = PestCaseStatus.Monitoring)
        elsewhere("status" to JsonPrimitive("Resolved"), "resolvedOn" to JsonPrimitive(day(-1).toString()))

        val asked = assertThrows(AskFirst::class.java) { runBlocking { session().editCase(opened.toString(), form) } }
        assertEquals("Resolved", data("pestCases", ProblemRecords.thrips).text("status"))

        val conflict = (asked.question as EditQuestion.Newer).conflicts.single()
        assertEquals(listOf("status", "resolvedOn"), conflict.unit.fields)
        session().editCase(opened.toString(), form, EditAnswers().pick(conflict, EditChoice.Mine))
        val after = data("pestCases", ProblemRecords.thrips)
        assertEquals("Monitoring", after.text("status"))
        assertEquals(null, after.text("resolvedOn"))
    }

    @Test
    fun aCaseDeletedWhileItsFormWasOpenOnlyComesBackWhenAskedFor() = runBlocking {
        val opened = data("pestCases", ProblemRecords.thrips)
        val form = CaseWrites.form(opened, TimeZone.UTC).copy(intervalDays = 9)
        session().deleteCase(ProblemRecords.thrips)

        val asked = assertThrows(AskFirst::class.java) { runBlocking { session().editCase(opened.toString(), form) } }
        assertEquals(EditQuestion.Deleted, asked.question)
        assertTrue(data("pestCases", ProblemRecords.thrips).text("deletedAt") != null)

        session().editCase(opened.toString(), form, EditAnswers(bringBack = true))
        val after = data("pestCases", ProblemRecords.thrips)
        assertEquals(null, after.text("deletedAt"))
        assertEquals("9", after.text("intervalDays"))
        assertEquals("true", after.text("fromNewerVersion"))
    }
}
