package app.stikling.problems

import android.app.Application
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.awaitNode
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.problems.ProblemRecords.collection
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.id
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The pest and problem screens over the in-memory store. Today is Thursday 17 December 2026. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProblemsScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val space = MainSpaces.collection
    private val store = MemoryRecordStore()
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }
    private var closed = false

    @Before
    fun seed() = runBlocking { store.collection() }

    private fun model(over: RecordStore = store, active: ActiveRecords = ActiveRecords()): ProblemsViewModel {
        var made = 0
        return ProblemsViewModel(app.activity.application as Application) {
            ProblemsSession(over, active, clock, TimeZone.UTC, "en", newId = { id(9000 + ++made) })
        }
    }

    private fun show(model: ProblemsViewModel, target: String = "") {
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme { ProblemsScreen(target, model, onClose = { closed = true }) }
            }
        }
        model.load()
    }

    private fun waitFor(text: String) {
        app.waitUntil(10_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(text: String) = app.onNodeWithText(text).performScrollTo().performClick()

    private fun all(kind: String) = runBlocking { store.list(space, kind).map { it.data } }

    @Test
    fun theListShowsTheDueCaseTheProblemAndTheResolvedCase() {
        show(model())

        waitFor("Pests and problems")
        app.onNodeWithText("Due now (1)").assertExists()
        app.onNodeWithText("Thrips").assertExists()
        app.onNodeWithText("Problems (1)").assertExists()
        app.onNodeWithText("Yellow leaves · 5 days").assertExists()
        app.onNodeWithText("Resolved (1)").assertExists()
        app.onNodeWithText("Spider mites").assertExists()
    }

    @Test
    fun aTreatmentLoggedOnACaseIsSavedAndShownInItsHistory() {
        show(model())
        waitFor("Thrips")

        tap("Thrips")
        waitFor("Delete case")
        tap("Log treatment")
        waitFor("What you used")
        app.onNodeWithText("What you used").performScrollTo().performTextInput("Soap spray")
        // The heading and the button say the same
        app.onAllNodesWithText("Log treatment")[1].performScrollTo().performClick()

        waitFor("Delete case")
        val saved = all("pestTreatments").single()
        assertEquals("Soap spray", saved["what"]!!.jsonPrimitive.content)
        assertEquals("2026-12-17", saved["occurredOn"]!!.jsonPrimitive.content)
        // Nothing else was picked, so the next one follows the case's interval
        assertEquals("null", saved["nextDueOn"].toString())
    }

    @Test
    fun aProblemIsClosedWithHowItEnded() {
        show(model(), "problem:${ProblemRecords.yellow}")
        waitFor("What happened")

        tap("It's over")
        waitFor("How did it end?")
        tap("Got better")

        waitFor("It came back")
        app.onNodeWithText("Over after 5 days: got better").assertExists()
        val saved = all("problems").single()
        assertEquals("GotBetter", saved["outcome"]!!.jsonPrimitive.content)
        assertEquals("2026-12-17", saved["closedOn"]!!.jsonPrimitive.content)
    }

    @Test
    fun aNewProblemIsSavedAndItsPageOpens() {
        show(model(), "report:${ProblemRecords.fig}")
        waitFor("What do you see?")
        app.onNodeWithText("Save").assertIsNotEnabled()

        tap("Spots on leaves")
        tap("Save")

        waitFor("What happened")
        assertEquals(2, all("problems").size)
        assertEquals(1, all("timeline").size)
        tap("Back")
        // The form is gone, so Back leaves
        app.waitUntil(5_000) { closed }
    }

    @Test
    fun aResolvedCaseWithAStoppedPlanOnlySaysWhenItStopped() {
        val stopped = TodayRecords.day(-70)
        runBlocking {
            store.saveLocal(listOf(TodayRecords.record(
                "pestCases",
                """{"id":"${ProblemRecords.oldMites}","pest":"SpiderMites","startedOn":"${TodayRecords.day(-90)}","status":"Resolved","resolvedOn":"${TodayRecords.day(-60)}","scope":"PickedPlants","plantIds":["${ProblemRecords.fig}"],"intervalDays":5,"planName":"Spray twice","planStartedOn":"${TodayRecords.day(-80)}","planStoppedOn":"$stopped","planSteps":[{"id":"${id(7010)}","daysAfter":0,"what":"Alcohol spray"}]}""",
            )))
        }
        val words = ProblemWords(RuntimeEnvironment.getApplication().resources)
        val expected = words.text(R.string.problems_case_plan_stopped_closed, words.date(stopped))
        show(model(), "case:${ProblemRecords.oldMites}")

        waitFor(expected)
        app.onNodeWithText("The case goes on at its interval.", substring = true).assertDoesNotExist()
    }

    @Test
    fun aViewerSeesTheCaseAndTheProblemButNoButtonsThatWrite() {
        val viewer = ActiveRecords(Login(null), id(98), id(97), CollectionRole.Viewer)
        runBlocking {
            store.saveLocal(
                listOf(
                    RawRecord.read(viewer.space, "plants", """{"id":"${ProblemRecords.fern}","nickname":"Fern"}"""),
                    RawRecord.read(
                        viewer.space, "pestCases",
                        """{"id":"${ProblemRecords.thrips}","pest":"Thrips","startedOn":"2026-12-07","status":"Active","scope":"PickedPlants","plantIds":["${ProblemRecords.fern}"],"intervalDays":7}""",
                    ),
                ),
            )
        }
        show(model(active = viewer), "case:${ProblemRecords.thrips}")

        waitFor("Treatments")
        app.onNodeWithText("Log treatment").assertDoesNotExist()
        app.onNodeWithText("Edit").assertDoesNotExist()
        app.onNodeWithText("Delete case").assertDoesNotExist()
        app.onNodeWithContentDescription("Seen here, Fern").assertDoesNotExist()
    }

    @Test
    fun aCaseWithNoPlantPickedIsRefusedAndNothingIsSaved() {
        show(model(), "new")
        waitFor("What you found")

        tap("Open case")

        waitFor("Pick at least one plant.")
        assertEquals(2, all("pestCases").size)
    }

    @Test
    fun anUpdateThatSaysNothingIsRefused() {
        show(model(), "update:${ProblemRecords.yellow}")
        waitFor("What did you do?")

        tap("Save")

        waitFor("Say how it looks, what you did or write a note.")
        assertEquals(0, all("problemUpdates").size)
    }

    @Test
    fun aSaveThatFailsKeepsWhatWasTypedAndSaysSo() {
        val failing = object : RecordStore by store {
            override suspend fun saveLocal(records: List<RawRecord>): Unit = error("no room on the disk")
        }
        show(model(failing), "update:${ProblemRecords.yellow}")
        waitFor("What did you do?")

        app.onNodeWithText("Note").performScrollTo().performTextInput("Spreading to a third leaf")
        tap("Save")

        waitFor("That wasn't saved. Try again.")
        app.onNodeWithText("Spreading to a third leaf").assertExists()
        assertEquals(0, all("problemUpdates").size)
    }

    @Test
    fun aReadThatFailsShowsAnErrorAndNoHalfList() {
        val failing = object : RecordStore by store {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
                if (kind == "pestTreatments") error("unreadable") else store.list(space, kind)
        }
        show(model(failing))

        waitFor("Couldn't read what is saved on this phone.")
        app.onNodeWithText("Thrips").assertDoesNotExist()
        app.onNodeWithText("Open a pest case").assertDoesNotExist()
    }

    @Test
    fun aSecondTapWhileAWriteRunsSavesNothingMore() {
        val gate = CompletableDeferred<Unit>()
        var saves = 0
        val slow = object : RecordStore by store {
            override suspend fun saveLocal(records: List<RawRecord>) {
                saves++
                gate.await()
                store.saveLocal(records)
            }
        }
        val model = model(slow)
        show(model, "update:${ProblemRecords.yellow}")
        waitFor("What did you do?")
        app.onNodeWithText("Note").performScrollTo().performTextInput("Once")

        tap("Save")
        app.waitUntil(5_000) { saves == 1 }
        app.onNodeWithText("Save").assertIsNotEnabled()
        app.runOnUiThread { model.write("update", After.Back) { reopen(ProblemRecords.yellow) } }
        gate.complete(Unit)

        // The form was opened by itself, so saving it leaves
        app.waitUntil(10_000) { app.onAllNodesWithText("Save").fetchSemanticsNodes().isNotEmpty() && closed }
        assertEquals(1, saves)
        assertEquals(1, all("problemUpdates").size)
    }

    @Test
    fun aTapOnBackCountsAlsoWhenThePageGetsReadyUnderTheFinger() {
        val gate = CompletableDeferred<Unit>()
        val slow = object : RecordStore by store {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                gate.await()
                return store.list(space, kind)
            }
        }
        val model = model(slow)
        show(model)
        val back = app.onNodeWithText("Back")
        back.performTouchInput { down(center) }

        gate.complete(Unit)
        waitFor("Due now (1)")
        back.performTouchInput { up() }

        app.waitUntil(5_000) { closed }
    }

    /** Types a note in the case's form, and saves it after the note was changed somewhere else. */
    private fun askAboutTheNote() {
        waitFor("Edit case")
        app.onNodeWithText("On the new leaf").performScrollTo().performTextReplacement("Typed here")
        val stored = all("pestCases").single { it["id"]!!.jsonPrimitive.content == ProblemRecords.thrips }
        runBlocking { store.saveLocal(listOf(RawRecord.read(space, "pestCases", stored.toString().replace("On the new leaf", "From elsewhere")))) }
        tap("Save")
        waitFor("There is a newer version")
        app.awaitNode(hasText("There is a newer version") and isFocused())
    }

    @Test
    fun aQuestionBelongsToTheFormItWasAskedIn() {
        val model = model()
        show(model, "edit:${ProblemRecords.thrips}")
        askAboutTheNote()

        show(model, "edit:${ProblemRecords.oldMites}")
        waitFor("Edit case")
        app.waitForIdle()

        app.onNodeWithText("There is a newer version").assertDoesNotExist()
    }

    @Test
    fun aQuestionWaitsWhileSomethingElseIsWrongWithTheForm() {
        show(model(), "edit:${ProblemRecords.thrips}")
        askAboutTheNote()
        app.onNodeWithText("Treat every").performScrollTo().performTextReplacement("0")

        tap("Save")

        waitFor("Treat at least every day, so the interval has to be 1 or more.")
        app.onNodeWithText("There is a newer version").assertDoesNotExist()
    }
}
