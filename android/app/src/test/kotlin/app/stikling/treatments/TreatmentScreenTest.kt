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
        waitFor("Fern checks")
        app.onNodeWithText("1. Look at leaf").assertExists()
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
}
