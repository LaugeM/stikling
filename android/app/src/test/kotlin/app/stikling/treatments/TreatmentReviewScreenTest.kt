package app.stikling.treatments

import android.app.Application
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.core.problems.TreatmentPlanDraft
import app.stikling.core.problems.TreatmentStep
import app.stikling.core.storage.*
import app.stikling.problems.ProblemsScreen
import app.stikling.problems.ProblemsSession
import app.stikling.problems.ProblemsViewModel
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TreatmentReviewScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val memory = MemoryRecordStore()
    private val owner = ActiveRecords()
    private val session = TreatmentSession(memory, owner, "en", { true }, {}, fixedClock, TimeZone.UTC)
    private fun recipe(method: String, wait: Int) = raw("treatmentRecipes", 91,
        """"name":"Saved recipe","ingredients":[],"method":"$method","daysBeforeEating":$wait""")
    private fun waitFor(label: String) = app.waitUntil(10_000) {
        app.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
    private fun tap(label: String) = app.onNodeWithText(label).performScrollTo().performClick()
    private fun round() {
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { TreatmentScreen(session, "round:${tid(1)}", 0) {} } }
        }
        waitFor("0 of 2 plants")
    }
    private fun currentRound() = runBlocking {
        memory.list(owner.space, "pestTreatments").single { it.data.field("occurredOn")?.jsonPrimitive?.content == "2026-12-17" }
    }
    private fun checkMethodAtFirstTick() {
        waitFor("As displayed")
        runBlocking { memory.saveLocal(listOf(recipe("Edited after opening", 9))) }
        tap("Fern")
        waitFor("1 of 2 plants")
        val saved = currentRound()
        assertEquals("As displayed", saved.data.field("method")?.jsonPrimitive?.content)
        assertEquals("3", saved.data.field("daysBeforeEating").toString())
    }

    @Test fun theFirstTickKeepsTheVersionInheritedFromThePreviousTreatment() {
        runBlocking {
            seedRound(memory)
            memory.saveLocal(listOf(recipe("As displayed", 3), raw("pestTreatments", 99,
                """"caseId":"${tid(1)}","kind":"Treated","occurredOn":"2026-12-16","recipeId":"${tid(91)}"""")))
        }
        round()
        checkMethodAtFirstTick()
    }

    @Test fun theFirstTickKeepsTheVersionSelectedInANewDraft() {
        runBlocking {
            seedRound(memory)
            memory.saveLocal(listOf(recipe("As displayed", 3)))
        }
        round()
        tap("Saved recipe")
        checkMethodAtFirstTick()
    }

    @Test fun anOversizedPlanIsRefusedAndAnAlreadyImportedOneCanStillBeFixed() = runBlocking {
        val steps = listOf(0, Int.MAX_VALUE, 1).mapIndexed { i, n -> TreatmentStep(tid(30 + i), n, "Check", null, null) }
        assertTrue(runCatching { session.savePlan(tid(20), null, TreatmentPlanDraft("Too long",null,steps,null)) }.isFailure)
        assertTrue(memory.list(owner.space, "treatmentPlans").isEmpty())
        session.savePlan(tid(21), null, draft("Good plan"))
        val bad = raw("treatmentPlans", 20, """"name":"Imported","future":7,"steps":[{"id":"${tid(30)}","daysAfter":0,"what":"Check"},{"id":"${tid(31)}","daysAfter":2147483647,"what":"Wait"},{"id":"${tid(32)}","daysAfter":1,"what":"Check again"}]""")
        memory.saveLocal(listOf(bad))
        val page = session.plans()
        assertEquals(listOf("Good plan","Imported"), page.plans.map { it.draft.name })
        val imported = page.plans.last()
        session.savePlan(tid(20), imported.raw.json, imported.draft.copy(steps = imported.draft.steps.dropLast(1)))
        assertEquals(2, session.plans().plans.last().draft.steps.size)
        assertEquals("7", session.plans().plans.last().raw.data["future"].toString())
    }

    private fun showCase(complete: Boolean) {
        val all = """"${tid(2)}","${tid(3)}""""
        val first = if (complete) "" else all
        val last = if (complete) all else """"${tid(2)}""""
        fun treatment(n: Int, time: String, ids: String) = raw("pestTreatments", n,
            """"caseId":"${tid(1)}","kind":"Treated","occurredOn":"2026-12-17","createdAt":"2026-12-17T09:00:00Z","updatedAt":"2026-12-17T${time}Z","treatedPlantIds":[$ids]""")
        runBlocking {
            seedRound(memory)
            memory.saveLocal(listOf(treatment(11,"09:05:00",first), treatment(12,"09:10:00",last)))
        }
        val model = ProblemsViewModel(app.activity.application as Application) {
            ProblemsSession(memory, owner, fixedClock, TimeZone.UTC, "en")
        }
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme {
                ProblemsScreen("case:${tid(1)}", model, {}, space = owner.space.id, treatmentPage = { _, _ -> })
            } }
        }
        model.load()
        waitFor("Delete case")
    }

    @Test fun theNewestCompleteRoundDoesNotShowAContinueButtonForAnOlderUnfinishedOne() {
        showCase(true)
        app.onNodeWithText("Start today's treatment").assertExists()
        app.onNodeWithText("Continue today's treatment").assertDoesNotExist()
    }

    @Test fun theNewestIncompleteRoundShowsContinueEvenWhenAnOlderOneWasFinished() {
        showCase(false)
        app.onNodeWithText("Continue today's treatment").assertExists()
    }

    @Test fun aTickThatFindsANewerNoteCanBeSavedWithThatNote() {
        fun treatment(note: String) = raw("pestTreatments", 11,
            """"caseId":"${tid(1)}","kind":"Treated","occurredOn":"2026-12-17","treatedPlantIds":[],"notes":"$note"""")
        runBlocking {
            seedRound(memory)
            memory.saveLocal(listOf(treatment("Before")))
        }
        round()
        app.onNode(hasText("Notes") and hasSetTextAction()).performTextReplacement("Mine")
        runBlocking { memory.saveLocal(listOf(treatment("Elsewhere"))) }
        tap("Fern")
        waitFor("There is a newer version")
        tap("The newer one")
        tap("Save changes")
        waitFor("1 of 2 plants")
        assertEquals("Elsewhere", currentRound().data.field("notes")!!.jsonPrimitive.content)
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h720dp-night", fontScale = 2f)
    fun aRoomCanBeTickedAndUntickedInDanishAtDoubleTextSize() {
        runBlocking { seedRound(memory) }
        val danish = TreatmentSession(memory, owner, "da", { true }, {}, fixedClock, TimeZone.UTC)
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { TreatmentScreen(danish, "round:${tid(1)}", 0) {} } }
        }
        waitFor("0 af 2 planter")
        tap("Kryds alle 2 af · Intet rum")
        waitFor("2 af 2 planter")
        app.onNodeWithText("Fern").performScrollTo().assertIsOn()
        tap("Fjern krydsene · Intet rum")
        waitFor("0 af 2 planter")
        app.onNodeWithText("Fig").performScrollTo().assertIsOff()
    }

    @Test fun theAnswerToANewerPlanSurvivesRecreation() {
        val application = app.activity.application as StiklingApplication
        val records = runBlocking { application.records.open() }
        val real = TreatmentSession(records, owner, "en", { true }, {}, fixedClock, TimeZone.UTC)
        val opened = runBlocking {
            real.savePlan(tid(20), null, draft())
            real.plans().plans.single().raw
        }
        application.collectionView.value = CollectionView(MainSpaces.collection, System.nanoTime())
        app.waitUntil(10_000) { application.sync.state.value.active?.space == MainSpaces.collection }
        app.onNodeWithText("More").performClick()
        tap("Treatment plans")
        waitFor("Sample")
        tap("Edit")
        waitFor("Name")
        app.onNode(hasText("Name") and hasSetTextAction()).performTextReplacement("Mine")
        runBlocking { real.savePlan(tid(20), opened.json, draft("Elsewhere")) }
        tap("Save changes")
        waitFor("There is a newer version")
        tap("What you typed")
        app.activityRule.scenario.recreate()
        waitFor("There is a newer version")
        app.onNodeWithText("What you typed").assertIsSelected()
        tap("Save changes")
        app.waitUntil(10_000) { app.onAllNodesWithText("Edit plan").fetchSemanticsNodes().isEmpty() }
        assertEquals("Mine", runBlocking { real.plans().plans.single().draft.name })
    }
}
