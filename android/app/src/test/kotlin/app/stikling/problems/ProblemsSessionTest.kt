package app.stikling.problems

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.care.SubjectType
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.model.Pest
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.model.PestScope
import app.stikling.core.model.PestTreatmentKind
import app.stikling.core.model.ProblemSign
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.problems.CaseRead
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
import app.stikling.core.today.ProblemForm
import app.stikling.core.today.UpdateForm
import app.stikling.photos.PhotoTarget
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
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
    fun aCheckOfAPlantIsSavedWithoutACaseAndAHelperCannotSaveOne() = runBlocking {
        session().checkPlant(ProblemRecords.fig, day(-1), " Under the leaves ")

        val saved = all("pestTreatments").single()
        assertEquals("Checked", saved.text("kind"))
        assertEquals(ProblemRecords.fig, saved.text("plantId"))
        assertEquals("00000000-0000-0000-0000-000000000000", saved.text("caseId"))
        assertEquals(day(-1).toString(), saved.text("occurredOn"))
        assertEquals("Under the leaves", saved.text("notes"))
        assertTrue("pestTreatments" to saved.text("id") in queued())

        val helper = session(active = ActiveRecords(role = CollectionRole.Helper))
        assertTrue(runCatching { helper.checkPlant(ProblemRecords.fig, day(0), "") }.isFailure)
        assertEquals(1, all("pestTreatments").size)
    }

    @Test
    fun foundSomeCannotPutANewSightingOnASoldPlant() = runBlocking {
        val session = session()
        val before = data("pestCases", ProblemRecords.thrips)
        store.put("plants", """{"id":"${ProblemRecords.fig}","nickname":"Fig","status":"Sold"}""")
        assertTrue(runCatching { session.foundOnCase(ProblemRecords.thrips, ProblemRecords.fig) }.isFailure)
        assertEquals(before, data("pestCases", ProblemRecords.thrips))
        assertTrue(all("timeline").isEmpty())
    }

    @Test
    fun foundSomeCannotPutANewSightingOnACaseThatWasClosedMeanwhile() = runBlocking {
        val session = session()
        assertTrue(runCatching { session.foundOnCase(ProblemRecords.oldMites, ProblemRecords.fern) }.isFailure)
        assertTrue(all("timeline").isEmpty())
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
            data("problems", ProblemRecords.yellow).toString(), UpdateForm(day(0), "Worse", listOf("MovedIt"), "Spreading", day(3)),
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
    fun resumingTheCaseKeepsAnUntouchedFindingAndItsHistoryThatArrivedWhileTheFormWasOpen() = runBlocking {
        val session = session()
        val caseId = ProblemRecords.thrips
        val fern = ProblemRecords.fern
        val fig = ProblemRecords.fig
        store.edit(RecordKey(space, "pestCases", caseId),
            listOf(JsonEdit.Set(listOf(JsonStep.Field("status")), JsonPrimitive("Monitoring"))))
        fun found(view: CaseRead) = view.view.case.foundOnPlantIds.toSet()
        val opened = session.load().cases.first { it.id == caseId }
        assertTrue(opened.view.isCheck)
        // The user takes their tick off Fern. Fig is marked on another device before Save.
        val before = found(opened)
        val mine = FoundChecks().pick(fern, false, before)
        session.seen(caseId, listOf(fig), emptyList())
        val latest = session.load().cases.first { it.id == caseId }
        val fresh = found(latest)
        val undone = mine.pick(fern, true, before)
        assertEquals(FoundChecks(), undone)
        assertEquals(fresh, undone.checked(fresh))
        assertEquals(setOf(fig), mine.checked(fresh))
        val (add, remove) = mine.changes(latest.view.plants.map { it.id }.toSet())
        session.seen(caseId, add, remove, resume = true)

        assertEquals(listOf(fig), data("pestCases", caseId).list("foundOnPlantIds"))
        val keptLine = all("timeline").single { it.text("subjectId") == fig }
        assertEquals(null, keptLine.text("deletedAt"))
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

        session.stopPlan(ProblemRecords.thrips, requireNotNull(CaseWrites.planToStop(data("pestCases", ProblemRecords.thrips))))
        assertEquals(day(0).toString(), data("pestCases", ProblemRecords.thrips).text("planStoppedOn"))
    }

    /** Device A opened Move on the shown step; the second session finishes it before Save. */
    @Test
    fun aMoveDoesNotPostponeEitherStepAfterAnotherDeviceCompletesTheShownOne() = runBlocking {
        val one = id(7020)
        val two = id(7021)
        val caseId = id(702)
        store.put(
            "pestCases", """{"id":"$caseId","startedOn":"${day(-3)}","planStartedOn":"${day(-3)}","planSteps":[{"id":"$one","what":"Spray"},{"id":"$two","daysAfter":5,"what":"Rinse"}]}""",
        )
        val phone = session()
        val shown = phone.load().cases.single { it.id == caseId }.view
        val first = requireNotNull(shown.step).id
        val otherDevice = session()
        otherDevice.treat(caseId, TreatInput(PestTreatmentKind.Treated, day(0), stepId = first, round = shown.round))
        assertEquals(two, phone.load().cases.single { it.id == caseId }.view.step?.id)
        val savesBefore = saves
        assertTrue("The open Move no longer names a current step",
            runCatching { phone.moveStep(caseId, first, shown.round, day(9)) }.isFailure)
        assertTrue("Neither the completed nor the next step was moved", all("putOffs").isEmpty())
        assertEquals(savesBefore, saves)
        assertEquals(day(5), phone.load().cases.single { it.id == caseId }.view.nextDue)
    }

    /** In a repeating plan the id can be unchanged but Move is for one round, not the next. */
    @Test
    fun anOldMoveCannotDelayANewRoundOrAStoppedOrDeletedCase() = runBlocking {
        val caseId = id(705)
        val first = id(7050)
        store.put(
            "pestCases", """{"id":"$caseId","startedOn":"${day(-3)}","planStartedOn":"${day(-3)}","planRepeatAfterDays":5,"planSteps":[{"id":"$first","what":"Spray"}]}""",
        )
        val phone = session()
        val other = session()
        other.skip(caseId, first, 1)
        assertEquals(2, phone.load().cases.single { it.id == caseId }.view.round)
        assertTrue("The identity includes the round", runCatching { phone.moveStep(caseId, first, 1, day(9)) }.isFailure)
        phone.moveStep(caseId, first, 2, day(7)) // A newly opened Move for round two still works.
        val before = all("putOffs")
        other.stopPlan(caseId, requireNotNull(CaseWrites.planToStop(data("pestCases", caseId))))
        assertTrue(runCatching { phone.moveStep(caseId, first, 2, day(11)) }.isFailure)
        other.deleteCase(caseId)
        assertTrue(runCatching { phone.moveStep(caseId, first, 2, day(12)) }.isFailure)
        assertEquals(before, all("putOffs"))
    }

    /** A late tap or a delayed screen write must not log the same plan step for two devices. */
    @Test
    fun aStepAlreadyLoggedByAnotherDeviceCannotBeLoggedOrSkippedAgain() = runBlocking {
        val caseId = id(706)
        val first = id(7060)
        val second = id(7061)
        store.put(
            "pestCases", """{"id":"$caseId","startedOn":"${day(-3)}","planStartedOn":"${day(-3)}","planSteps":[{"id":"$first","what":"Spray"},{"id":"$second","what":"Rinse"}]}""",
        )
        val phone = session()
        val secondDevice = session()
        val input = TreatInput(PestTreatmentKind.Treated, day(0), what = "Soap", stepId = first, round = 1)
        secondDevice.treat(caseId, input)
        val oldLog = runCatching { phone.treat(caseId, input.copy(note = "Stale form")) }
        val oldSkip = runCatching { phone.skip(caseId, first, 1) }
        assertEquals("Stale log and skip must not append more treatments", 1, all("pestTreatments").size)
        assertTrue(oldLog.isFailure && oldSkip.isFailure)
        // The next step, or a treatment deliberately off plan, can still be recorded.
        phone.treat(caseId, input.copy(stepId = null, round = 0, note = "Extra treatment"))
        val extra = all("pestTreatments").single { it.text("notes") == "Extra treatment" }
        assertEquals(JsonNull, extra["planStepId"])
        assertEquals("0", extra.text("planRound"))
        assertEquals(second, phone.load().cases.single { it.id == caseId }.view.step?.id)
        phone.skip(caseId, second, 1)
        assertEquals(3, all("pestTreatments").size)
    }

    @Test
    fun aStaleTreatAgainTapCanFinishWithoutChangingAnActiveOrResolvedCase() = runBlocking {
        val session = session()
        for (case in listOf(ProblemRecords.thrips, ProblemRecords.oldMites)) {
            val before = data("pestCases", case)
            session.treatAgain(case)
            assertEquals(before, data("pestCases", case))
        }
        assertEquals(0, saves)
        assertTrue(all("pestTreatments").isEmpty())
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
    fun resubmittingARestoredNoSignsFormDoesNotDuplicateItsCommittedCheck() = runBlocking {
        val opening = id(80)
        val stopped = ProblemsSession(store, ActiveRecords(), clock, TimeZone.UTC, "en",
            saved = { throw kotlin.coroutines.cancellation.CancellationException("Stopped before acknowledgment") },
            newId = { id(9000 + ++made) })
        assertThrows(kotlin.coroutines.cancellation.CancellationException::class.java) {
            runBlocking { stopped.checkPlant(ProblemRecords.fig, day(0), "Clean", opening) }
        }
        val original = all("pestTreatments").single()
        session().checkPlant(ProblemRecords.fig, day(0), "Clean", opening)
        assertEquals(listOf(original), all("pestTreatments"))
        // What was changed on the restored form is kept, on the same check
        session().checkPlant(ProblemRecords.fig, day(-1), "One web", opening)
        val changed = all("pestTreatments").single()
        assertEquals("One web", changed.text("notes"))
        assertEquals(day(-1).toString(), changed.text("occurredOn"))
        // Corrected on another device since, so the person is asked before it is replaced
        session().checkPlant(ProblemRecords.fig, day(-1), "One web", opening)
        val asked = assertThrows(AskFirst::class.java) {
            runBlocking { session().checkPlant(ProblemRecords.fig, day(-1), "Two webs", opening) }
        }.question as EditQuestion.Newer
        assertEquals(changed, all("pestTreatments").single())
        val conflict = asked.conflicts.single()
        assertEquals(listOf("notes"), conflict.fields)
        session().checkPlant(ProblemRecords.fig, day(-1), "Two webs", opening, EditAnswers().pick(conflict, EditChoice.Newer))
        assertEquals(changed, all("pestTreatments").single())
        session().checkPlant(ProblemRecords.fig, day(-1), "Two webs", opening, EditAnswers().pick(conflict, EditChoice.Mine))
        assertEquals("Two webs", all("pestTreatments").single().text("notes"))
        // Deleted on another device, and stripped down to its dates by sync
        val stripped = """{"id":"$opening","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2027-01-01T00:00:00Z","deletedAt":"2027-01-01T00:00:00Z"}"""
        store.put("pestTreatments", stripped)
        assertEquals(EditQuestion.Deleted, assertThrows(AskFirst::class.java) {
            runBlocking { session().checkPlant(ProblemRecords.fig, day(-1), "Two webs", opening) }
        }.question)
        session().checkPlant(ProblemRecords.fig, day(-1), "Two webs", opening, EditAnswers(bringBack = true))
        val back = all("pestTreatments").single()
        assertEquals("it is no longer deleted", null, back.text("deletedAt"))
        assertEquals("Two webs", back.text("notes"))
        assertEquals("Checked", back.text("kind"))
        assertEquals(ProblemRecords.fig, back.text("plantId"))
        // A separate inspection can still be recorded on the same day.
        session().checkPlant(ProblemRecords.fig, day(0), "Checked again", id(81))
        assertEquals(2, all("pestTreatments").size)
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

    private suspend fun addedUpdate(note: String? = "Spreading"): JsonObject {
        session().addUpdate(data("problems", ProblemRecords.yellow).toString(), UpdateForm(day(-1), "Worse", emptyList(), note, day(3)))
        return all("problemUpdates").single()
    }

    @Test
    fun anUpdateIsCorrectedWithItsLineAndUnknownFieldsStay() = runBlocking {
        val id = addedUpdate().text("id")!!
        store.saveLocal(listOf(RawRecord.read(space, "problemUpdates",
            JsonObject(data("problemUpdates", id) + ("fromNewerVersion" to JsonPrimitive(true))).toString())))
        val opened = data("problemUpdates", id).toString()

        session().editUpdate(data("problems", ProblemRecords.yellow).toString(), opened,
            UpdateForm(day(-2), "Better", listOf("MoreLight"), null, null))

        val saved = data("problemUpdates", id)
        assertEquals("Better", saved.text("trend"))
        assertEquals(day(-2).toString(), saved.text("occurredOn"))
        assertEquals(null, saved.text("lookAgainOn"))
        assertEquals("true", saved.text("fromNewerVersion"))
        val line = all("timeline").single()
        assertTrue("Spreading" !in line.text("text")!!)
        assertTrue("timeline" to line.text("id") in queued())
    }

    // Import may leave a corrupt history link. Open exactly the problem and update the screen would have loaded.
    private suspend fun importedUpdate(plant: String, problemId: String = ProblemRecords.yellow): JsonObject {
        store.put("timeline", """{"id":"${id(821)}","subjectId":"$plant","kind":"Change","event":"Problem",
            "text":"New leaf","lines":[],"occurredAt":"2026-12-15T12:00:00+00:00","photoIds":["${id(822)}"]}""")
        store.put("problemUpdates", """{"id":"${id(820)}","problemId":"$problemId","occurredOn":"${day(-2)}",
            "trend":"Same","note":"One pale leaf","timelineEntryId":"${id(821)}"}""")
        return data("problemUpdates", id(820))
    }

    @Test
    fun editingAnUpdateCannotRewriteAnotherPlantsPhotoHistory() = runBlocking {
        val update = importedUpdate(ProblemRecords.fig)
        val before = data("timeline", id(821))
        val session = session()
        assertEquals(emptyList<String>(), session.load().problems.single().updates.single().photoIds)
        session.editUpdate(data("problems", ProblemRecords.yellow).toString(), update.toString(),
            UpdateForm(day(-1), "Worse", emptyList(), "Two pale leaves", null))
        assertEquals("Two pale leaves", data("problemUpdates", id(820)).text("note"))
        assertEquals(before, data("timeline", id(821)))
    }

    @Test
    fun deletingAnUpdateCannotStripAnotherPlantsHistory() = runBlocking {
        val update = importedUpdate(ProblemRecords.fig)
        val before = data("timeline", id(821))
        val session = session()
        assertEquals(emptyList<String>(), session.load().problems.single().updates.single().photoIds)
        session.removeUpdate(update.text("id")!!)
        assertTrue(data("problemUpdates", id(820)).text("deletedAt") != null)
        assertEquals(before, data("timeline", id(821)))
    }

    @Test
    fun aForeignPhotoCannotBeTheOnlyContentOfAnEditedUpdate() = runBlocking {
        val update = importedUpdate(ProblemRecords.fig)
        val before = data("timeline", id(821))
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                session().editUpdate(data("problems", ProblemRecords.yellow).toString(), update.toString(),
                    UpdateForm(day(-1), null, emptyList(), null, null))
            }
        }
        assertEquals(update, data("problemUpdates", id(820)))
        assertEquals(before, data("timeline", id(821)))
    }

    @Test
    fun deletingAnUpdateWithAMissingParentDoesNotTouchTheUnprovenHistory() = runBlocking {
        val update = importedUpdate(ProblemRecords.fig, problemId = id(899))
        val before = data("timeline", id(821))
        session().removeUpdate(update.text("id")!!)
        assertTrue(data("problemUpdates", id(820)).text("deletedAt") != null)
        assertEquals(before, data("timeline", id(821)))
    }

    @Test
    fun editingThenRemovingAnUpdateStillRewritesAndKeepsItsOwnPhotoHistory() = runBlocking {
        val update = importedUpdate(ProblemRecords.fern)
        val session = session()
        assertEquals(listOf(id(822)), session.load().problems.single().updates.single().photoIds)
        session.editUpdate(data("problems", ProblemRecords.yellow).toString(), update.toString(),
            UpdateForm(day(-1), "Worse", emptyList(), "Two pale leaves", null))
        val edited = data("timeline", id(821))
        assertTrue(edited.text("text")!!.contains("Two pale leaves"))
        assertTrue(edited.text("occurredAt")!!.startsWith(day(-1).toString()))
        assertEquals(listOf(id(822)), edited.list("photoIds"))
        session.removeUpdate(update.text("id")!!)
        val after = data("timeline", id(821))
        assertEquals("Photo", after.text("kind"))
        assertEquals(null, after.text("event"))
        assertEquals(null, after.text("deletedAt"))
        assertEquals(listOf(id(822)), after.list("photoIds"))
    }

    @Test
    fun anUpdateChangedInBothPlacesIsAskedAbout() = runBlocking {
        val opened = addedUpdate()
        val id = opened.text("id")!!
        val problem = data("problems", ProblemRecords.yellow).toString()
        session().editUpdate(problem, opened.toString(), UpdateForm(day(-1), "Worse", emptyList(), "From elsewhere", day(3)))

        val mine = UpdateForm(day(-1), "Worse", emptyList(), "From here", day(3))
        val asked = assertThrows(AskFirst::class.java) { runBlocking { session().editUpdate(problem, opened.toString(), mine) } }
        assertEquals("From elsewhere", data("problemUpdates", id).text("note"))

        val conflict = (asked.question as EditQuestion.Newer).conflicts.single()
        session().editUpdate(problem, opened.toString(), mine, EditAnswers().pick(conflict, EditChoice.Mine))
        assertEquals("From here", data("problemUpdates", id).text("note"))
    }

    @Test
    fun aNewUpdateBringsBackAProblemThatWasDeletedMeanwhileOnlyWhenAskedFor() = runBlocking {
        val opened = data("problems", ProblemRecords.yellow)
        store.saveLocal(listOf(RawRecord.read(space, "problems",
            JsonObject(opened + ("deletedAt" to JsonPrimitive("2026-12-17T10:00:00+00:00"))).toString())))
        val form = UpdateForm(day(0), "Same", emptyList(), null, null)

        val asked = assertThrows(AskFirst::class.java) { runBlocking { session().addUpdate(opened.toString(), form) } }
        assertEquals(EditQuestion.Deleted, asked.question)
        assertEquals(0, all("problemUpdates").size)

        session().addUpdate(opened.toString(), form, answers = EditAnswers(bringBack = true))
        assertEquals(null, data("problems", ProblemRecords.yellow).text("deletedAt"))
        assertEquals("true", data("problems", ProblemRecords.yellow).text("fromNewerVersion"))
        assertEquals(1, all("problemUpdates").size)
    }

    @Test
    fun photosOnAnUpdateGoOnItsLineAndStayOnTheHistoryWhenItIsRemoved() = runBlocking {
        val photo = StoredPhoto(id(77), 400, 300, null, null, TodayRecords.now)
        val target = PhotoTarget(space, SubjectType.Plant, id(950), draft = true)
        var goesTo = ""
        val session = ProblemsSession(store, ActiveRecords(), clock, TimeZone.UTC, "en", saved = { saves++ }, newId = { id(9000 + ++made) },
            saveWithPhotos = { _, plantId, plan ->
                goesTo = plantId
                store.saveLocal(plan(store, listOf(photo)))
            })

        session.addUpdate(data("problems", ProblemRecords.yellow).toString(), UpdateForm(day(0), null, emptyList(), null, null), target)

        // Sync and the other screens are told, as after every other write
        assertEquals(1, saves)
        assertEquals(ProblemRecords.fern, goesTo)
        assertEquals(ProblemRecords.fern, all("photos").single().text("subjectId"))
        assertEquals(id(77), data("plants", ProblemRecords.fern).text("coverPhotoId"))
        assertEquals(listOf(id(77)), all("timeline").single().list("photoIds"))
        val update = session.load().problems.single().updates.single()
        assertEquals(listOf(id(77)), update.photoIds)

        session.removeUpdate(update.id)
        val line = all("timeline").single()
        assertEquals(null, line.text("deletedAt"))
        assertEquals("Photo", line.text("kind"))
        assertEquals(listOf(id(77)), line.list("photoIds"))
        assertEquals(emptyList<Any>(), session.load().problems.single().updates)
    }

    private fun withPhoto(photoId: String) = ProblemsSession(
        store, ActiveRecords(), clock, TimeZone.UTC, "en", saved = { saves++ }, newId = { id(9000 + ++made) },
        saveWithPhotos = { _, _, plan ->
            store.saveLocal(plan(store, listOf(StoredPhoto(photoId, 400, 300, null, null, TodayRecords.now))))
        },
    )

    private val onForm = PhotoTarget(space, SubjectType.Plant, id(950), draft = true)

    @Test
    fun aTreatmentCannotDiscardAWaitingPhotoWhenNoPlantIsLeftToChoose() = runBlocking {
        val session = withPhoto(id(77))
        val input = TreatInput(PestTreatmentKind.Treated, day(0), "Soap")
        assertTrue(runCatching { session.treat(ProblemRecords.thrips, input, onForm, null) }.isFailure)
        assertTrue(all("pestTreatments").isEmpty())
        assertTrue(all("photos").isEmpty())
        assertEquals(0, saves)
        // The form is still there; choosing a plant saves its photo in the same transaction.
        session.treat(ProblemRecords.thrips, input, onForm, ProblemRecords.fern)
        assertEquals(1, all("pestTreatments").size)
        assertEquals(ProblemRecords.fern, all("photos").single().text("subjectId"))
    }

    @Test
    fun aTreatmentsPhotosGoOnThePlantTheyAreOf() = runBlocking {
        withPhoto(id(77)).treat(ProblemRecords.thrips, TreatInput(PestTreatmentKind.Treated, day(-1), "Soap"), onForm, ProblemRecords.fern)

        assertEquals(1, saves)
        val treatment = all("pestTreatments").single()
        val line = all("timeline").single()
        assertEquals(treatment.text("id"), line.text("pestTreatmentId"))
        assertEquals("Treated for thrips: Soap", line.text("text"))
        assertEquals(listOf(id(77)), line.list("photoIds"))
        val photo = session().load().cases.single { it.id == ProblemRecords.thrips }.photos.single()
        assertEquals(id(77) to ProblemRecords.fern, photo.id to photo.plant.id)
        assertEquals(treatment.text("id"), photo.treatmentId)
    }

    @Test
    fun aNewCasesPhotosGoOnTheLineForWhereItWasFound() = runBlocking {
        val form = CaseForm(
            pest = Pest.Mealybugs, startedOn = day(-1), status = PestCaseStatus.Active, resolvedOn = null,
            scope = PestScope.Everywhere, placeId = null, plantIds = emptyList(), foundOnPlantIds = emptyList(),
            intervalDays = 7, notes = null,
        )

        val made = withPhoto(id(77)).openCase(form, null, onForm, ProblemRecords.fig)

        assertEquals(1, saves)
        assertEquals(listOf(ProblemRecords.fig), data("pestCases", made).list("foundOnPlantIds"))
        assertEquals(listOf(id(77)), all("timeline").single().list("photoIds"))
        val photo = session().load().cases.single { it.id == made }.photos.single()
        assertEquals(ProblemRecords.fig to null, photo.plant.id to photo.treatmentId)
    }

    @Test
    fun nothingNewGoesOnAPlantThatWasDeletedMeanwhile() = runBlocking {
        val opened = data("problems", ProblemRecords.yellow).toString()
        store.saveLocal(listOf(RawRecord.read(space, "plants",
            JsonObject(data("plants", ProblemRecords.fern) + ("deletedAt" to JsonPrimitive("2026-12-17T10:00:00+00:00"))).toString())))

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { session().addUpdate(opened, UpdateForm(day(0), "Same", emptyList(), null, null)) }
        }
        assertEquals(0, all("problemUpdates").size)
        assertEquals(0, saves)
    }

    @Test
    fun aProblemIsChangedAndDeletedWithItsUpdates() = runBlocking {
        addedUpdate()
        val opened = data("problems", ProblemRecords.yellow).toString()

        session().editProblem(opened, ProblemForm(day(-6), listOf("Spots"), "On two leaves", null))

        val saved = data("problems", ProblemRecords.yellow)
        assertEquals(listOf("Spots"), saved.list("signs"))
        assertEquals("On two leaves", saved.text("note"))
        assertEquals(day(-6).toString(), saved.text("startedOn"))
        assertEquals("true", saved.text("fromNewerVersion"))
        // The form the first one opened from is older now, and the same field is changed in both
        assertThrows(AskFirst::class.java) {
            runBlocking { session().editProblem(opened, ProblemForm(day(-5), listOf("YellowLeaves"), "On one leaf", null)) }
        }

        session().removeProblem(ProblemRecords.yellow)
        for (kind in listOf("problems", "problemUpdates", "timeline"))
            assertTrue(kind, all(kind).all { it.text("deletedAt") != null })
        assertEquals(emptyList<Any>(), session().load().problems)
    }

    @Test
    fun onlyAnEditorChangesAnUpdate() = runBlocking {
        val update = addedUpdate()
        val problem = data("problems", ProblemRecords.yellow).toString()
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            val other = session(active = ActiveRecords(Login(null), id(98), id(97), role))
            val form = UpdateForm(day(0), "Better", emptyList(), null, null)
            assertThrows(NotAllowedException::class.java) { runBlocking { other.addUpdate(problem, form) } }
            val seen = ProblemForm(day(-6), listOf("Spots"), null, null)
            assertThrows(NotAllowedException::class.java) { runBlocking { other.editProblem(problem, seen) } }
            assertThrows(NotAllowedException::class.java) { runBlocking { other.removeProblem(ProblemRecords.yellow) } }
            assertThrows(NotAllowedException::class.java) { runBlocking { other.editUpdate(problem, update.toString(), form) } }
            assertThrows(NotAllowedException::class.java) { runBlocking { other.removeUpdate(update.text("id")!!) } }
        }
        assertEquals(update, all("problemUpdates").single())
    }

    @Test
    fun aPlantIsOnlyMarkedAsDiedWhenAskedAndAnUpToDateChangeAsksAgain() = runBlocking {
        val session = session()
        val opened = data("plants", ProblemRecords.fern).toString()
        assertEquals("Active", data("plants", ProblemRecords.fern).text("status") ?: "Active")

        session.markDied(ProblemRecords.fern, opened, "Yellow leaves, spots")

        val died = data("plants", ProblemRecords.fern)
        assertEquals("Died", died.text("status"))
        assertEquals("Yellow leaves, spots", died.text("causeOfDeath"))
        assertEquals(day(0).toString(), died.text("statusSince"))
        assertTrue("The plant died is on its history", all("timeline").any {
            it.text("subjectId") == ProblemRecords.fern && it.text("text")?.startsWith("Status: Died") == true
        })

        // Sold somewhere else since the question opened, and the person hasn't said which counts
        val openedOther = data("plants", ProblemRecords.fig).toString()
        store.edit(RecordKey(space, "plants", ProblemRecords.fig),
            listOf(JsonEdit.Set(listOf(JsonStep.Field("status")), JsonPrimitive("Sold"))))
        assertThrows(AskFirst::class.java) {
            runBlocking { session.markDied(ProblemRecords.fig, openedOther, "Spots") }
        }
        assertEquals("Sold", data("plants", ProblemRecords.fig).text("status"))
    }

    @Test
    fun aTreatmentTickedOffOneByOneStartsWithNoPlantsTickedAndKeepsTheMentionsInItsNote() = runBlocking {
        val session = session()
        val fern = """{"kind":"Plant","id":"${ProblemRecords.fern}","name":"Fern"}"""
        val fig = """{"kind":"Plant","id":"${ProblemRecords.fig}","name":"Fig"}"""
        val picked = Json.parseToJsonElement("[$fern,$fig]").jsonArray.map { it.jsonObject }

        val ticking = session.treat(
            ProblemRecords.thrips,
            TreatInput(PestTreatmentKind.Treated, day(0), what = "Soap", note = "On @Fern only", picked = picked, ticking = true),
        )
        val whole = data("pestTreatments", ticking)
        assertEquals(ticking, whole.text("id"))
        // An empty list, unlike a null one, means the plants are ticked off one by one on its checklist
        assertEquals("[]", whole["treatedPlantIds"].toString())
        // A name that was taken out of the words stops being a mention
        assertEquals(listOf(ProblemRecords.fern), whole["mentions"]!!.jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content })

        session.treat(ProblemRecords.thrips, TreatInput(PestTreatmentKind.Treated, day(0), what = "Soap", note = "All at once"))
        val wholeCase = all("pestTreatments").first { it.text("what") == "Soap" && it.text("id") != ticking }
        assertEquals(JsonNull, wholeCase["treatedPlantIds"])
        assertEquals(JsonNull, wholeCase["mentions"])
    }

    @Test
    fun aCheckKeepsTheMentionsInItsNoteAndNeverGetsATickList() = runBlocking {
        val fig = """{"kind":"Plant","id":"${ProblemRecords.fig}","name":"Fig"}"""
        val picked = Json.parseToJsonElement("[$fig]").jsonArray.map { it.jsonObject }
        session().treat(
            ProblemRecords.thrips,
            TreatInput(PestTreatmentKind.Checked, day(0), note = "Beside @Fig", picked = picked, ticking = true),
        )

        val check = all("pestTreatments").single()
        assertEquals(ProblemRecords.fig, check["mentions"]!!.jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content)
        assertEquals(JsonNull, check["treatedPlantIds"])
    }
}
