package app.stikling.treatments

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.account.Login
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TreatmentScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val memory = MemoryRecordStore()
    private val application = RuntimeEnvironment.getApplication() as StiklingApplication

    @After fun closeTheStore() = runBlocking { application.records.close() }

    private fun show(path: String, store: RecordStore = memory, owner: ActiveRecords = ActiveRecords()) {
        val session = TreatmentSession(store, owner, "en", { true }, {}, fixedClock, TimeZone.UTC)
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { TreatmentScreen(session, path, 0) {} } }
        }
    }

    private fun waitFor(label: String) = app.waitUntil(10_000) {
        app.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
    private fun tap(label: String) = app.onNodeWithText(label).performScrollTo().performClick()
    private fun field(label: String) = app.onNode(hasText(label) and hasSetTextAction())
    private fun type(label: String, value: String) = field(label).performScrollTo().performTextReplacement(value)

    @Test fun anEmptyPageCanSaveAPlanAndShowItsStep() {
        show("plans")
        waitFor("No plans yet.")
        tap("Add a plan")
        waitFor("Name")
        type("Name", "Fern checks")
        type("What", "Look at leaf")
        tap("Add plan")
        // The name is in the form too, so it is the step that shows that the plan was saved
        waitFor("1. Look at leaf")
        assertEquals(1, runBlocking { memory.list(MainSpaces.collection, "treatmentPlans").size })
    }

    @Test fun anInvalidPlanStaysOpenAndNamesTheFieldsThatNeedAttention() {
        show("plans")
        waitFor("No plans yet.")
        tap("Add a plan")
        tap("Add plan")
        waitFor("Give the plan a name.")
        app.onNodeWithText("Say what each step uses.").assertExists()
        assertTrue(runBlocking { memory.list(MainSpaces.collection, "treatmentPlans").isEmpty() })
    }

    @Test fun removingAnotherStepLeavesAnInvalidIntervalVisibleAndDoesNotSave() {
        val plan = raw("treatmentPlans", 20,
            """"name":"Inspect","steps":[{"id":"${tid(21)}","daysAfter":0,"what":"First"},{"id":"${tid(22)}","daysAfter":10,"what":"Second"},{"id":"${tid(23)}","daysAfter":4,"what":"Third"}]""")
        runBlocking { memory.saveLocal(listOf(plan)) }
        show("plans")
        waitFor("Inspect")
        tap("Edit")
        val days = app.onAllNodes(hasText("Days after the step before") and hasSetTextAction())
        days.assertCountEquals(2)
        days[0].performScrollTo().performTextReplacement("7,5")
        tap("Remove step 3")
        tap("Save changes")
        waitFor("A step after the first comes at least a day later.")
        field("Days after the step before").assertTextContains("7,5")
        assertEquals(plan.data, runBlocking { memory.find(plan.key) }!!.data)

        type("Days after the step before", "10")
        tap("Save changes")
        // The plan showed 10 days before the edit too, so it is the stored plan that shows the save is done
        app.waitUntil(10_000) { runBlocking { memory.find(plan.key) }!!.data != plan.data }
        waitFor("2. Second, 10 days later")
        val saved = runBlocking { memory.find(plan.key) }!!.data.field("steps")!!.jsonArray
        assertEquals(listOf(0, 10), saved.map { it.jsonObject.field("daysAfter")!!.jsonPrimitive.int })
    }

    @Test fun aWriteFailureKeepsTheNoteAndRetryCommitsJustOneTick() {
        runBlocking { seedRound(memory) }
        var fails = true
        val failing = object : RecordStore by memory {
            override suspend fun saveLocal(records: List<RawRecord>) {
                if (fails) error("Synthetic failure")
                memory.saveLocal(records)
            }
        }
        show("round:${tid(1)}", failing)
        waitFor("0 of 2 plants")
        type("Notes", "Seen on this visit")
        tap("Fern")
        waitFor("That wasn't saved. Try again.")
        field("Notes").assertTextContains("Seen on this visit")
        assertTrue(runBlocking { memory.list(MainSpaces.collection, "pestTreatments").isEmpty() })
        fails = false
        tap("Fern")
        waitFor("1 of 2 plants")
        val item = runBlocking { memory.list(MainSpaces.collection, "pestTreatments").single() }
        assertEquals("\"Seen on this visit\"", item.data.field("notes").toString())
    }

    @Test fun aSecondTapWhileTheFirstTickIsSavingDoesNotSaveAgain() {
        runBlocking { seedRound(memory) }
        val gate = CompletableDeferred<Unit>()
        var attempts = 0
        val slow = object : RecordStore by memory {
            override suspend fun saveLocal(records: List<RawRecord>) {
                attempts++
                gate.await()
                memory.saveLocal(records)
            }
        }
        show("round:${tid(1)}", slow)
        waitFor("0 of 2 plants")
        tap("Fern")
        app.waitUntil(10_000) { attempts == 1 }
        app.onNodeWithText("Fern").performTouchInput { click() }
        gate.complete(Unit)
        waitFor("1 of 2 plants")
        assertEquals(1, attempts)
    }

    @Test fun aHelperCanReadButCannotEditTheChecklist() {
        val owner = ActiveRecords(Login(null), tid(40), tid(41), CollectionRole.Helper)
        runBlocking { seedRound(memory, owner.space) }
        show("round:${tid(1)}", owner = owner)
        waitFor("0 of 2 plants")
        app.onNodeWithText("Fern").assertExists()
        app.onNodeWithText("What you used").assertDoesNotExist()
        app.onNodeWithText("Fern").assertHasNoClickAction()
        app.onAllNodesWithText("Tick all", substring = true).assertCountEquals(0)
    }

    @Test fun aViewerCanReadAPlanButCannotOpenItsEditor() {
        val owner = ActiveRecords(Login(null), tid(40), tid(41), CollectionRole.Viewer)
        runBlocking { memory.saveLocal(listOf(raw("treatmentPlans", 20,
            """"name":"Visible plan","steps":[{"id":"${tid(21)}","daysAfter":0,"what":"Check"}]""", owner.space))) }
        show("plans", owner = owner)
        waitFor("Visible plan")
        app.onNodeWithText("Edit").assertDoesNotExist()
        app.onNodeWithText("Add a plan").assertDoesNotExist()
    }

    @Test fun theRealMoreEntryPreservesThePlanFormAfterRecreation() {
        val application = app.activity.application as StiklingApplication
        runBlocking { application.records.open().saveLocal(emptyList()) }
        application.collectionView.value = CollectionView(MainSpaces.collection, System.nanoTime())
        app.waitUntil(10_000) { application.sync.state.value.active?.space == MainSpaces.collection }
        app.onNodeWithText("More").performClick()
        waitFor("Pests and problems")
        app.onNodeWithText("CARE").assertExists()
        tap("Treatment plans")
        waitFor("No plans yet.")
        tap("Add a plan")
        type("Name", "Only a draft")
        type("What", "Inspect")
        RuntimeEnvironment.setQualifiers("+w907dp-h412dp-land")
        app.activityRule.scenario.recreate()
        waitFor("Name")
        field("Name").assertTextContains("Only a draft")
        field("What").assertTextContains("Inspect")
        assertTrue(runBlocking { application.records.open().list(MainSpaces.collection, "treatmentPlans").isEmpty() })
    }

    @Test fun aProblemsCaseOpensItsChecklistAndBackReturnsToTheCase() {
        runBlocking { seedRound(application.records.open()) }
        application.collectionView.value = CollectionView(MainSpaces.collection, System.nanoTime())
        app.waitUntil(10_000) { application.sync.state.value.active?.space == MainSpaces.collection }
        app.onNodeWithText("More").performClick()
        waitFor("Pests and problems")
        tap("Pests and problems")
        waitFor("Other")
        tap("Other")
        waitFor("Delete case")
        tap("Start today's treatment")
        waitFor("0 of 2 plants")
        app.onNodeWithText("Fern").assertExists()
        tap("Back to the case")
        waitFor("Delete case")
        app.onNodeWithText("0 of 2 plants").assertDoesNotExist()
    }

    @Test fun aSavedPlanKeepsTheStepOrderAndRepeatDays() {
        show("plans")
        waitFor("No plans yet.")
        tap("Add a plan")
        waitFor("Name")
        type("Name", "Mite routine")
        type("What", "Spray")
        tap("Add a step")
        val whats = app.onAllNodes(hasText("What") and hasSetTextAction())
        whats.assertCountEquals(2)
        whats[1].performScrollTo().performTextReplacement("Release mites")
        tap("Move step 2 up")
        tap("Start over after the last step")
        type("Days before step 1 again", "14")
        tap("Add plan")
        // The name is in the form too, so it is the step that shows that the plan was saved
        waitFor("1. Release mites")
        app.onNodeWithText("2. Spray, 7 days later").assertExists()
        val saved = runBlocking { memory.list(MainSpaces.collection, "treatmentPlans").single() }.data
        assertEquals("Mite routine", saved.field("name")!!.jsonPrimitive.content)
        val steps = saved.field("steps")!!.jsonArray
        assertEquals(2, steps.size)
        assertEquals("Release mites", steps[0].jsonObject.field("what")!!.jsonPrimitive.content)
        assertEquals(0, steps[0].jsonObject.field("daysAfter")!!.jsonPrimitive.int)
        assertEquals("Spray", steps[1].jsonObject.field("what")!!.jsonPrimitive.content)
        assertEquals(7, steps[1].jsonObject.field("daysAfter")!!.jsonPrimitive.int)
        assertEquals(14, saved.field("repeatAfterDays")!!.jsonPrimitive.int)
    }
}
