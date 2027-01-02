package app.stikling.problems

import android.app.Application
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusManager
import app.stikling.Restart
import app.stikling.settle
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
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
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.problems.ProblemRecords.collection
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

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

    /** The save ends on the main thread, which only runs here when it is let to. */
    private fun waitForClose() = app.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        closed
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
    fun theCaseOpensItsOfflinePestGuideAndReturnsToTheSameCase() {
        show(model())
        waitFor("Thrips")
        tap("Thrips")
        waitFor("About thrips")
        tap("About thrips")
        waitFor("Mistaken for")
        app.onNode(hasText("Back") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        waitFor("About thrips")
        app.onNodeWithText("Delete case").assertExists()
    }

    @Test
    fun aProblemOpensTheHistoryItHasSignsInCommonWith() {
        runBlocking {
            store.put("problems", """{"id":"${id(802)}","subjectId":"${ProblemRecords.fig}","startedOn":"2026-03-01",
              "closedOn":"2026-03-18","outcome":"GotBetter","signs":["YellowLeaves"],"note":"From the previous problem"}""")
            store.put("problemUpdates", """{"id":"${id(803)}","problemId":"${id(802)}","occurredOn":"2026-03-10","did":["MovedIt"]}""")
        }
        show(model())
        waitFor("Yellow leaves · 5 days")
        tap("Yellow leaves · 5 days")
        waitFor("Before, with yellow leaves")
        val previous = "Mar 2026 · Moved it · got better"
        tap(previous)
        waitFor("From the previous problem")
        app.runOnUiThread { app.activity.onBackPressedDispatcher.onBackPressed() }
        waitFor("Before, with yellow leaves")
        app.onNodeWithText(previous).assertExists()
    }

    @Test
    fun aPartlyFilledFormKeepsItsOffsetThroughAColdStartAndASlowReload() {
        val restart = Restart(app)
        var current = model()
        lateinit var focus: FocusManager
        restart.show {
            focus = LocalFocusManager.current
            ProblemsScreen("", current, onClose = {})
        }
        current.load()
        waitFor("Yellow leaves · 5 days")
        tap("Yellow leaves · 5 days")
        waitFor("Change what you saw")
        tap("Change what you saw")
        waitFor("Two old leaves")
        app.onNodeWithText("Two old leaves").performScrollTo().performTextReplacement("Still typing")
        app.runOnIdle { focus.clearFocus() }
        app.onNodeWithText("Cancel").performScrollTo()
        app.settle()
        val formScroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyDescendant(hasText("Cancel"))
        fun offset() = app.onNode(formScroll).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val before = offset()
        assertTrue("The form was scrolled below the fold", before > 0f)
        restart.stop()
        val gate = CompletableDeferred<Unit>()
        val delayed = object : RecordStore by store {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                gate.await()
                return store.list(space, kind)
            }
        }
        restart.start { current = model(delayed) }
        current.load()
        waitFor("Back")
        app.onNodeWithText("Still typing").assertDoesNotExist()
        // The small loading layout has been measured before the records arrive.
        app.settle()
        gate.complete(Unit)
        waitFor("Still typing")
        app.settle()
        assertEquals(before, offset(), 1f)
        assertEquals("Two old leaves", all("problems").single()["note"]!!.jsonPrimitive.content)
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
    fun aStaleNoSignsFormDoesNotCreateACheckOnAPlantThatHasLeft() {
        show(model(), Pages.checkPlant(ProblemRecords.fig))
        waitFor("Check for pests")
        app.onNodeWithText("Notes (optional)").performScrollTo().performTextInput("Under the leaves")
        runBlocking { store.put("plants", """{"id":"${ProblemRecords.fig}","nickname":"Fig","status":"Sold"}""") }
        tap("No signs")
        waitFor("That plant isn't in the collection any more.")
        assertEquals(0, all("pestTreatments").size)
    }

    @Test
    fun noSignsOnAPlantIsSavedAndSaid() {
        show(model(), Pages.checkPlant(ProblemRecords.fig))
        waitFor("Check for pests")
        app.onNodeWithText("Fig").assertExists()
        app.onNodeWithText("Notes (optional)").performScrollTo().performTextInput("Under the leaves")
        tap("No signs")

        waitForClose()
        val saved = all("pestTreatments").single()
        assertEquals(ProblemRecords.fig, saved["plantId"]!!.jsonPrimitive.content)
        assertEquals("Under the leaves", saved["notes"]!!.jsonPrimitive.content)
        assertEquals("2026-12-17", saved["occurredOn"]!!.jsonPrimitive.content)
        assertEquals("Checked for pests, no signs.", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun foundPestsGoOnAnOpenCaseAndBackDoesNotReturnToTheCheck() {
        show(model(), Pages.checkPlant(ProblemRecords.fig))
        waitFor("Found some")
        tap("Found some")
        waitFor("Found pests")
        // The resolved case isn't one to add it to
        app.onNodeWithText("Spider mites").assertDoesNotExist()
        tap("Thrips")

        waitFor("Delete case")
        val case = all("pestCases").single { it["id"]!!.jsonPrimitive.content == ProblemRecords.thrips }
        assertEquals(
            listOf(ProblemRecords.fern, ProblemRecords.fig), case["foundOnPlantIds"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(0, all("pestTreatments").size)
        app.onNodeWithText("Back").performClick()
        waitForClose()
    }

    @Test
    fun foundPestsWithNoOpenCaseStartANewOneOnThePlant() {
        runBlocking {
            store.put("pestCases", """{"id":"${ProblemRecords.thrips}","pest":"Thrips","startedOn":"${TodayRecords.day(-10)}","status":"Resolved","resolvedOn":"${TodayRecords.day(-1)}","scope":"PickedPlants","plantIds":["${ProblemRecords.fern}"]}""")
        }
        show(model(), Pages.checkPlant(ProblemRecords.fig))
        waitFor("Found some")
        tap("Found some")
        app.waitForIdle()
        app.onNodeWithText("Found pests").assertDoesNotExist()
        tap("Open case")

        waitFor("Delete case")
        val made = all("pestCases").single { it["status"]!!.jsonPrimitive.content == "Active" }
        assertEquals(listOf(ProblemRecords.fig), made["foundOnPlantIds"]!!.jsonArray.map { it.jsonPrimitive.content })
        app.onNodeWithText("Back").performClick()
        waitForClose()
    }

    @Test
    fun anOpenProblemListsTheDaysBeforeItAndANearbyCaseOpens() {
        val mealybugs = id(702)
        runBlocking {
            store.put("timeline", """{"id":"${id(850)}","subjectType":"Plant","subjectId":"${ProblemRecords.fern}","kind":"Change","text":"Moved to Kitchen","occurredAt":"${TodayRecords.day(-9)}T12:00:00+00:00"}""")
            store.put("careLogs", """{"id":"${id(851)}","plantId":"${ProblemRecords.fern}","kind":"Fertilised","occurredOn":"${TodayRecords.day(-8)}","products":[{"name":"Hydro feed","amount":2}]}""")
            store.put("placeReadings", """{"id":"${id(852)}","placeId":"${ProblemRecords.room}","day":"${TodayRecords.day(-6)}","lux":1200,"humidityPercent":40}""")
            store.put("pestCases", """{"id":"$mealybugs","pest":"Mealybugs","startedOn":"${TodayRecords.day(-7)}","status":"Active","scope":"PickedPlants","plantIds":["${ProblemRecords.fig}"],"foundOnPlantIds":["${ProblemRecords.fig}"]}""")
        }
        show(model(), "problem:${ProblemRecords.yellow}")
        waitFor("In the 30 days before")

        app.onNodeWithText("Moved to Kitchen").assertExists()
        app.onNodeWithText("Fertilised: Hydro feed, 2 ml/L").assertExists()
        app.onNodeWithText("Reading at Living room: 1,200 lux · 40%").assertExists()
        tap("Mealybugs on Fig nearby")

        waitFor("Delete case")
        app.onNodeWithText("Mealybugs").assertExists()
    }

    @Test
    fun aProblemWithNothingLoggedBeforeItSaysSoAndOneThatIsOverHasNoList() {
        show(model(), "problem:${ProblemRecords.yellow}")
        waitFor("Nothing was logged in the 30 days before.")

        tap("It's over")
        waitFor("How did it end?")
        tap("Got better")

        waitFor("It came back")
        app.onNodeWithText("In the 30 days before").assertDoesNotExist()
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
    fun anEmptySharedListOpensTheLocalCheckingGuideWithoutOfferingAnEdit() {
        val viewer = ActiveRecords(Login(null), id(98), id(97), CollectionRole.Viewer)
        show(model(active = viewer))
        waitFor("How to check for pests")
        app.onNodeWithText("Open a case").assertDoesNotExist()
        tap("How to check for pests")
        waitFor("Checking for pests")
        tap("Back to Pests and problems")
        waitFor("How to check for pests")
        app.onNodeWithText("Open a case").assertDoesNotExist()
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
        app.onNodeWithText("About thrips").assertExists()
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

        waitFor("Say how it looks, what you did, or add a note or a photo.")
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

    private fun putUpdate(photos: String = "") = runBlocking {
        store.put("timeline", """{"id":"${id(850)}","subjectType":"Plant","subjectId":"${ProblemRecords.fern}","occurredAt":"${TodayRecords.day(-2)}T12:00:00+00:00","kind":"Event","event":"Problem","text":"Worse","photoIds":[$photos]}""")
        store.put("problemUpdates", """{"id":"${id(810)}","problemId":"${ProblemRecords.yellow}","occurredOn":"${TodayRecords.day(-2)}","trend":"MuchWorse","did":["Prayed","MovedIt"],"note":"Spreading","lookAgainOn":"${TodayRecords.day(3)}","timelineEntryId":"${id(850)}"}""")
    }

    private fun openUpdate() {
        show(model(), "problem:${ProblemRecords.yellow}")
        waitFor("Change this update")
        tap("Change this update")
        waitFor("Delete update")
    }

    @Test
    fun anUpdateIsCorrectedAndWhatANewerVersionWroteStays() {
        putUpdate()
        openUpdate()
        app.onNodeWithText("Spreading").performScrollTo().performTextReplacement("Only one leaf")

        tap("Save")

        waitFor("Only one leaf")
        waitFor("What happened")
        val saved = all("problemUpdates").single()
        assertEquals("MuchWorse", saved["trend"]!!.jsonPrimitive.content)
        assertEquals("[\"Prayed\",\"MovedIt\"]", saved["did"].toString())
        assertEquals(TodayRecords.day(3).toString(), saved["lookAgainOn"]!!.jsonPrimitive.content)
    }

    private fun openProblem() {
        show(model(), "problem:${ProblemRecords.yellow}")
        waitFor("Change what you saw")
        tap("Change what you saw")
        waitFor("What do you see?")
    }

    @Test
    fun whatWasSeenIsChangedAndWhatANewerVersionWroteStays() {
        runBlocking {
            store.put("problems", """{"id":"${ProblemRecords.yellow}","subjectId":"${ProblemRecords.fern}","startedOn":"${TodayRecords.day(-5)}","signs":["Blushing","YellowLeaves"],"lookAgainOn":"${TodayRecords.day(1)}"}""")
        }
        openProblem()
        app.onNodeWithText("Yellow leaves").performScrollTo().assertIsSelected()
        // Nothing known is picked for a moment, and the one from the newer version is still enough to save
        tap("Yellow leaves")
        app.onNodeWithText("Save").performScrollTo().assertIsEnabled()
        tap("Spots on leaves")

        tap("Save")

        waitFor("What happened")
        val saved = all("problems").single()
        assertEquals("[\"Blushing\",\"Spots\"]", saved["signs"].toString())
        // Six days is shown as a week, and it is kept as it was
        assertEquals(TodayRecords.day(1).toString(), saved["lookAgainOn"]!!.jsonPrimitive.content)
    }

    @Test
    fun aProblemWithNoSignsCanNotBeSaved() {
        openProblem()

        tap("Yellow leaves")

        app.onNodeWithText("Save").performScrollTo().assertIsNotEnabled()
        app.onNodeWithText("What could it be?").assertDoesNotExist()
    }

    @Test
    fun aProblemIsDeletedOnlyAfterAYes() {
        putUpdate(photos = "\"${id(77)}\"")
        show(model())
        waitFor("Yellow leaves · 5 days")
        tap("Yellow leaves · 5 days")
        waitFor("Delete problem")

        tap("Delete problem")
        waitFor("Delete this problem and its updates? The lines on the plant's history go too, and any photos stay on it.")
        app.onNodeWithText("Cancel").performClick()
        assertEquals(null, all("problems").single()["deletedAt"])
        tap("Delete problem")
        waitFor("Delete this problem and its updates? The lines on the plant's history go too, and any photos stay on it.")
        app.onAllNodesWithText("Delete problem")[1].performClick()

        waitFor("Pests and problems")
        app.onNodeWithText("Yellow leaves · 5 days").assertDoesNotExist()
        assertEquals(true, all("problems").single()["deletedAt"]?.jsonPrimitive?.isString)
        assertEquals("Photo", all("timeline").single()["kind"]!!.jsonPrimitive.content)
    }

    @Test
    fun aClosedProblemOnAPlantThatIsGoneFromTheCollectionCanOnlyBeDeleted() {
        runBlocking {
            store.put("plants", """{"id":"${ProblemRecords.fern}","nickname":"Fern","status":"Died"}""")
        }
        show(model(), "problem:${ProblemRecords.yellow}")

        waitFor("Delete problem")
        app.onNodeWithText("Change what you saw").assertDoesNotExist()
    }

    @Test
    fun aProblemDeletedMeanwhileKeepsItsFormAndCanComeBack() {
        val model = model()
        show(model, "editProblem:${ProblemRecords.yellow}")
        waitFor("What do you see?")
        app.onNodeWithText("Two old leaves").performScrollTo().performTextReplacement("Three old leaves")
        runBlocking {
            val stored = store.find(RecordKey(space, "problems", ProblemRecords.yellow))!!.data
            store.put("problems", JsonObject(stored + ("deletedAt" to JsonPrimitive("2026-12-17T11:00:00+00:00"))).toString())
        }
        model.load()

        tap("Save")

        waitFor("This was deleted somewhere else")
        app.onNodeWithText("Its updates were deleted with it", substring = true).assertExists()
        tap("Undo the deletion and save")
        app.waitUntil(10_000) { all("problems").single()["note"]!!.jsonPrimitive.content == "Three old leaves" }
        assertEquals("null", all("problems").single()["deletedAt"].toString())
    }

    @Test
    fun anUpdateIsDeletedOnlyAfterAYes() {
        putUpdate()
        openUpdate()

        tap("Delete update")
        waitFor("Delete this update?")
        app.onAllNodesWithText("Cancel")[1].performClick()
        assertEquals(null, all("problemUpdates").single()["deletedAt"])
        tap("Delete update")
        waitFor("Delete this update?")
        app.onAllNodesWithText("Delete update")[1].performClick()

        waitFor("What happened")
        app.onNodeWithText("Spreading").assertDoesNotExist()
        assertEquals(1, all("problemUpdates").count { it["deletedAt"]?.jsonPrimitive?.isString == true })
    }

    @Test
    fun theQuestionSaysThatPhotosStay() {
        putUpdate(photos = "\"${id(77)}\"")
        openUpdate()

        tap("Delete update")

        waitFor("Delete this update? Its photos stay on the plant's history.")
    }

    @Test
    fun anUpdateDeletedMeanwhileKeepsItsFormAndCanComeBack() {
        putUpdate()
        val holdRefresh = CompletableDeferred<Unit>()
        val releaseRefresh = CompletableDeferred<Unit>()
        val model = model(object : RecordStore by store {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                if (kind == "problems" && holdRefresh.isCompleted) releaseRefresh.await()
                return store.list(space, kind)
            }
        })
        show(model, "editUpdate:${id(810)}")
        waitFor("Delete update")
        app.onNodeWithText("Spreading").performScrollTo().performTextReplacement("Only one leaf")
        runBlocking {
            for ((kind, id) in listOf("problems" to ProblemRecords.yellow, "problemUpdates" to id(810))) {
                val stored = store.find(RecordKey(space, kind, id))!!.data
                store.put(kind, JsonObject(stored + ("deletedAt" to JsonPrimitive("2026-12-17T11:00:00+00:00"))).toString())
            }
        }
        model.load()
        app.waitUntil(10_000) { app.onAllNodesWithText("Delete update").fetchSemanticsNodes().isEmpty() }
        app.onNode(hasSetTextAction() and hasText("Only one leaf")).assertExists()

        val confirm = hasText("Undo the deletion and save")
        // The first save publishes its question before it finishes reloading. The button can already be
        // visible then, but cannot take the second click yet. Exercise this ordering without a timing guess.
        holdRefresh.complete(Unit)
        try {
            tap("Save")
            waitFor("This was deleted somewhere else")
            app.onNodeWithText("The problem was deleted too.", substring = true).assertExists()
            app.onNode(confirm).assertIsNotEnabled()
            assertEquals("Spreading", all("problemUpdates").single()["note"]!!.jsonPrimitive.content)
        } finally {
            releaseRefresh.complete(Unit)
        }
        app.waitUntil(10_000) { app.onAllNodes(confirm and isEnabled()).fetchSemanticsNodes().size == 1 }
        tap("Undo the deletion and save")
        waitForClose()
        assertEquals("Only one leaf", all("problemUpdates").single()["note"]!!.jsonPrimitive.content)
        assertEquals("null", all("problemUpdates").single()["deletedAt"].toString())
        assertEquals("null", all("problems").single()["deletedAt"].toString())
    }

    @Test
    fun anUpdateWithOnlyPhotosCanComeBackWhenItWasDeletedMeanwhile() {
        putUpdate(photos = "\"${id(77)}\"")
        runBlocking {
            store.put("problemUpdates", """{"id":"${id(810)}","problemId":"${ProblemRecords.yellow}","occurredOn":"${TodayRecords.day(-2)}","note":"Spreading","timelineEntryId":"${id(850)}"}""")
        }
        val model = model()
        show(model, "editUpdate:${id(810)}")
        waitFor("Delete update")
        app.onNodeWithText("Spreading").performScrollTo().performTextReplacement("")
        runBlocking {
            val stored = store.find(RecordKey(space, "problemUpdates", id(810)))!!.data
            store.put("problemUpdates", JsonObject(stored + ("deletedAt" to JsonPrimitive("2026-12-17T11:00:00+00:00"))).toString())
        }
        model.load()
        app.waitUntil(10_000) { app.onAllNodesWithText("Delete update").fetchSemanticsNodes().isEmpty() }

        tap("Save")

        // Its photos stayed on the history, so there is still something to say
        waitFor("This was deleted somewhere else")
    }

    private fun closeAsDied() {
        show(model(), "problem:${ProblemRecords.yellow}")
        waitFor("What happened")
        tap("It's over")
        waitFor("How did it end?")
        tap("It died")
        waitFor("Mark the plant as died?")
    }

    private fun fern() = all("plants").first { it["id"]!!.jsonPrimitive.content == ProblemRecords.fern }

    @Test
    fun aProblemThatEndsWithThePlantDyingAsksBeforeThePlantIsMarked() {
        closeAsDied()
        // The signs of the problem are what is offered as what happened, as on the web
        app.onNode(hasSetTextAction() and hasText("Yellow leaves")).assertExists()
        app.onNodeWithText("What happened? (optional)").assertExists()
        // Nothing is marked until the person says yes
        assertEquals("Active", fern()["status"]?.jsonPrimitive?.content ?: "Active")

        tap("Mark as died")

        // The question is done and the problem's page is back
        waitFor("What happened")
        app.onNodeWithText("Mark the plant as died?").assertDoesNotExist()
        assertEquals("Died", fern()["status"]!!.jsonPrimitive.content)
        assertEquals("Yellow leaves", fern()["causeOfDeath"]!!.jsonPrimitive.content)
        assertEquals("2026-12-17", fern()["statusSince"]!!.jsonPrimitive.content)
        assertEquals("Marked as died.", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun aPlantSoldWhileTheCloseFormIsOpenIsAskedAboutBeforeItIsMarkedAsDied() {
        val model = model()
        show(model, "problem:${ProblemRecords.yellow}")
        waitFor("What happened")
        tap("It's over")
        waitFor("How did it end?")
        // Another device sold the plant while the close form was open, as a sync brings it
        runBlocking {
            val stored = store.find(RecordKey(space, "plants", ProblemRecords.fern))!!.data
            store.put("plants", JsonObject(stored + ("status" to JsonPrimitive("Sold"))).toString())
        }
        model.load()
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            model.state.value.book?.problems?.firstOrNull { it.id == ProblemRecords.yellow }
                ?.plantStored?.get("status")?.jsonPrimitive?.content == "Sold"
        }
        // A frame with the records read again, so the close form and the question see the plant as it is stored now
        app.settle()
        tap("It died")
        waitFor("Mark the plant as died?")

        tap("Mark as died")

        // The question starts from the plant as it was when the close form opened, so the sale is asked about
        waitFor("There is a newer version")
        assertEquals("Sold", fern()["status"]!!.jsonPrimitive.content)
    }

    private fun sellTheFern() = runBlocking {
        val stored = store.find(RecordKey(space, "plants", ProblemRecords.fern))!!.data
        store.put("plants", JsonObject(stored + ("status" to JsonPrimitive("Sold"))).toString())
    }

    private fun waitForSoldFern(model: ProblemsViewModel) {
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            model.state.value.book?.problems?.firstOrNull { it.id == ProblemRecords.yellow }
                ?.plantStored?.get("status")?.jsonPrimitive?.content == "Sold"
        }
        app.settle()
    }

    @Test
    fun aSaleIsStillAskedAboutWhenTheRecordsCouldNotBeReadForAWhile() {
        var broken = false
        val failing = object : RecordStore by store {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
                if (broken) error("unreadable") else store.list(space, kind)
        }
        val model = model(failing)
        show(model, "problem:${ProblemRecords.yellow}")
        waitFor("What happened")
        tap("It's over")
        waitFor("How did it end?")
        broken = true
        model.load()
        waitFor("Couldn't read what is saved on this phone.")
        sellTheFern()
        broken = false
        tap("Try again")
        waitForSoldFern(model)
        waitFor("How did it end?")
        tap("It died")
        waitFor("Mark the plant as died?")
        tap("Mark as died")

        waitFor("There is a newer version")
        assertEquals("Sold", fern()["status"]!!.jsonPrimitive.content)
    }

    @Test
    fun aCloseFormThatIsOpenedAgainStartsFromThePlantAsItIsNow() {
        val model = model()
        show(model, "problem:${ProblemRecords.yellow}")
        waitFor("What happened")
        tap("It's over")
        waitFor("How did it end?")
        tap("Back")
        waitFor("It's over")
        // Another device changed what belongs with the status, and the plant is still here
        runBlocking {
            val stored = store.find(RecordKey(space, "plants", ProblemRecords.fern))!!.data
            store.put("plants", JsonObject(stored + ("causeOfDeath" to JsonPrimitive("Too wet"))).toString())
        }
        model.load()
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            model.state.value.book?.problems?.firstOrNull { it.id == ProblemRecords.yellow }
                ?.plantStored?.get("causeOfDeath")?.jsonPrimitive?.content == "Too wet"
        }
        app.settle()
        tap("It's over")
        waitFor("How did it end?")
        tap("It died")
        waitFor("Mark the plant as died?")
        tap("Mark as died")

        // The form opened on the changed plant this time, so there is nothing newer to ask about
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            fern()["status"]?.jsonPrimitive?.content == "Died"
        }
    }

    @Test
    fun aProblemThatEndsWithThePlantDyingLeavesThePlantAliveWhenNotNow() {
        closeAsDied()
        tap("Not now")

        waitFor("What happened")
        app.onNodeWithText("Mark the plant as died?").assertDoesNotExist()
        assertEquals("Died", all("problems").single()["outcome"]!!.jsonPrimitive.content)
        assertEquals("Active", fern()["status"]?.jsonPrimitive?.content ?: "Active")
        assertTrue(all("timeline").none { it["text"]?.jsonPrimitive?.content?.startsWith("Status: Died") == true })
    }
}
