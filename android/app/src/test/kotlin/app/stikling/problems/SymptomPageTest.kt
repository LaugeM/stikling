package app.stikling.problems

import android.app.Application
import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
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
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What could it be?, and what the counts of a sticky trap caught. Today is Thursday 17 December 2026. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SymptomPageTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val store = MemoryRecordStore()
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }
    private var made = 0
    private var closed = false
    private val pestCase = "There is an open pest case on it"

    @Before
    fun seed() = runBlocking { store.collection() }

    private fun show(target: String, active: ActiveRecords = ActiveRecords()) {
        val model = ProblemsViewModel(app.activity.application as Application) {
            ProblemsSession(store, active, clock, TimeZone.UTC, "en", newId = { id(9000 + ++made) })
        }
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { ProblemsScreen(target, model, onClose = { closed = true }) } }
        }
        model.load()
    }

    private fun waitFor(text: String) =
        app.waitUntil(10_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun tap(text: String) = app.onNodeWithText(text).performScrollTo().performClick()

    /** What a screen reader says beside the heading of the causes. */
    private fun causes() = app.onNodeWithText("Likely causes").fetchSemanticsNode()
        .config.getOrNull(SemanticsProperties.StateDescription)

    @Test
    fun theAnswersChangeTheCausesAndNothingIsSaved() {
        val before = runBlocking { store.list(MainSpaces.collection, "problems").map { it.data } }
        show("problem:${ProblemRecords.yellow}")
        waitFor("What could it be?")

        tap("What could it be?")
        waitFor("Likely causes")
        assertEquals("Too dry, Cold or a draught, Pests", causes())

        tap("Wet")
        app.waitForIdle()
        assertEquals("Too wet at the roots, Cold or a draught, Pests", causes())
        app.onNodeWithText("Whether the pot drains and isn't standing in water.").assertExists()

        tap("Back")
        waitFor("What happened")
        assertEquals(before, runBlocking { store.list(MainSpaces.collection, "problems").map { it.data } })
    }

    @Test
    fun aFactThatIsNotRightCanBeUnticked() {
        show("problem:${ProblemRecords.yellow}")
        waitFor("What could it be?")
        tap("What could it be?")
        waitFor("Likely causes")

        app.onNodeWithText("Why it's listed: $pestCase").assertExists()
        app.onNodeWithText(pestCase).performScrollTo().assertIsOn().performClick()

        app.onNodeWithText(pestCase).assertIsOff()
        app.onNodeWithText("Why it's listed: $pestCase").assertDoesNotExist()
        assertEquals("Too dry, Cold or a draught", causes())
    }

    @Test
    fun theFormForSomethingWrongIsKeptWhileTheCheckIsOpen() {
        show("report:${ProblemRecords.fern}")
        waitFor("What do you see?")
        app.onNodeWithText("What could it be?").assertDoesNotExist()
        tap("Yellow leaves")
        app.onNode(hasSetTextAction() and hasText("Note")).performScrollTo().performTextInput("Since Monday")

        tap("What could it be?")
        waitFor("Likely causes")
        tap("Back")

        waitFor("What do you see?")
        app.onNode(hasSetTextAction() and hasText("Note")).assertTextContains("Since Monday")
        app.onNodeWithText("Yellow leaves").assertIsSelected()
    }

    @Test
    fun aPestCaseIsOpenedForThePlant() {
        show("problem:${ProblemRecords.yellow}")
        waitFor("What could it be?")
        tap("What could it be?")
        waitFor("Open a pest case")

        tap("Open a pest case")

        waitFor("What you found")
    }

    @Test
    fun aCaseOpenedFromTheCheckOfANewProblemIsDoneWithBoth() {
        show("report:${ProblemRecords.fern}")
        waitFor("What do you see?")
        tap("Yellow leaves")
        tap("What could it be?")
        waitFor("Open a pest case")
        tap("Open a pest case")
        waitFor("What you found")
        tap("Open case")
        waitFor("Delete case")

        tap("Back")

        app.waitUntil(5_000) { closed }
    }

    @Test
    fun theGuideAboutLookingForPestsOpensOverTheCheck() {
        show("problem:${ProblemRecords.yellow}")
        waitFor("What could it be?")
        tap("What could it be?")
        waitFor("Likely causes")

        tap("How to check for pests")
        waitFor("Checking for pests")

        app.onAllNodesWithText("Back").onLast().performClick()
        app.waitUntil(10_000) { app.onAllNodesWithText("Checking for pests").fetchSemanticsNodes().isEmpty() }
        app.onNodeWithText("Likely causes").assertExists()
    }

    @Test
    fun aSourceOpensInTheBrowser() {
        show("problem:${ProblemRecords.yellow}")
        waitFor("What could it be?")
        tap("What could it be?")
        waitFor("Likely causes")

        val source = app.onAllNodesWithText("UC IPM, Houseplant Problems (2020)")[0].performScrollTo()
        source.assertContentDescriptionEquals("UC IPM, Houseplant Problems (2020) (opens in the browser)")
        source.performClick()

        val opened = shadowOf(app.activity.application as Application).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, opened.action)
        assertEquals("ipm.ucanr.edu", opened.data?.host)
    }

    @Test
    fun aViewerCanLookButCannotOpenACase() {
        val viewer = ActiveRecords(Login(null), id(98), id(97), CollectionRole.Viewer)
        runBlocking {
            store.saveLocal(
                listOf(
                    RawRecord.read(viewer.space, "plants", """{"id":"${ProblemRecords.fern}","nickname":"Fern"}"""),
                    RawRecord.read(
                        viewer.space, "problems",
                        """{"id":"${ProblemRecords.yellow}","subjectId":"${ProblemRecords.fern}","startedOn":"${day(-5)}","signs":["Sticky"]}""",
                    ),
                ),
            )
        }
        show("problem:${ProblemRecords.yellow}", viewer)
        waitFor("What could it be?")

        tap("What could it be?")

        waitFor("Pests")
        app.onNodeWithText("Open a pest case").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun theCheckIsInDanish() {
        show("problem:${ProblemRecords.yellow}")
        val button = app.activity.getString(R.string.symptoms_check_button)
        waitFor(button)
        tap(button)
        waitFor(app.activity.getString(R.string.symptoms_causes_heading))
        app.onNodeWithText("Likely causes").assertDoesNotExist()
    }

    private fun count(number: Int, on: Int, onTrap: Int?, newTrap: Boolean = false, hour: Int = 8) = runBlocking {
        store.put(
            "pestTreatments",
            """{"id":"${id(number)}","caseId":"${ProblemRecords.thrips}","kind":"TrapCount","occurredOn":"${day(on)}","onTrap":$onTrap,"newTrap":$newTrap,"createdAt":"${day(on)}T%02d:00:00Z"}""".format(hour),
        )
    }

    private val chart = SemanticsMatcher("the catch per week") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.startsWith("Caught per week") }
    }

    @Test
    fun aTrapSaysWhatWasCaughtSinceLastTimeAndPerWeek() {
        count(910, on = -9, onTrap = 2)
        count(911, on = -2, onTrap = 12)
        show("case:${ProblemRecords.thrips}")

        waitFor("10 new ones on the trap in 7 days, about 10 a week.")
        val words = ProblemWords(app.activity.resources)
        assertEquals(
            listOf("Caught per week: 14 by ${words.date(day(-9))}, 10 by ${words.date(day(-2))}"),
            app.onNode(chart).fetchSemanticsNode().config[SemanticsProperties.ContentDescription],
        )
        app.onNodeWithText("Caught per week, worked out from each count.").assertExists()
    }

    @Test
    fun oneCountHasNoChart() {
        count(910, on = -9, onTrap = 1, newTrap = true)
        show("case:${ProblemRecords.thrips}")

        waitFor("1 new one on the trap in 1 day, about 7 a week.")
        app.onNode(chart).assertDoesNotExist()
    }

    @Test
    fun aCountOnTheSameDayAsTheLastLeavesOutTheDays() {
        count(910, on = -2, onTrap = 2)
        count(911, on = -2, onTrap = 12, hour = 9)
        show("case:${ProblemRecords.thrips}")

        waitFor("10 new ones on the trap.")
        app.onNode(chart).assertDoesNotExist()
    }

    @Test
    fun aTrapThatIsOnlyPutUpAsksForACount() {
        count(910, on = -9, onTrap = null, newTrap = true)
        show("case:${ProblemRecords.thrips}")

        waitFor("A new trap is up. Count it next time you look.")
        app.onNode(chart).assertDoesNotExist()
    }

    private fun watched(status: String = "Monitoring") = runBlocking {
        store.put(
            "pestCases",
            """{"id":"${ProblemRecords.thrips}","pest":"Thrips","startedOn":"${day(-30)}","status":"$status","scope":"PickedPlants","plantIds":["${ProblemRecords.fern}"],"foundOnPlantIds":["${ProblemRecords.fern}"],"intervalDays":7}""",
        )
        count(910, on = -9, onTrap = 2)
        show("case:${ProblemRecords.thrips}")
        waitFor("Count trap")
    }

    private fun countNow(onTrap: Int) {
        tap("Count trap")
        waitFor("Log count")
        app.onAllNodes(hasSetTextAction())[0].performTextInput(onTrap.toString())
        tap("Log count")
        app.waitUntil(10_000) { app.onAllNodesWithText("Log count").fetchSemanticsNodes().isEmpty() }
    }

    private val askOne = "There's a new one on the trap. Start treating again?"

    @Test
    fun aNewOneOnTheTrapOfAWatchedCaseAsksAboutTreatingAgain() {
        watched()
        app.onNodeWithText("Treat again").assertDoesNotExist()

        countNow(3)
        waitFor(askOne)
        tap("Treat again")

        // The case is treated again, and the form for the first treatment is open on top of it
        waitFor("What you used")
        val case = runBlocking { store.list(MainSpaces.collection, "pestCases") }.single { it.key.id == ProblemRecords.thrips }
        assertEquals("\"Active\"", case.data["status"].toString())
        tap("Back")
        waitFor("Count trap")
        app.onNodeWithText(askOne).assertDoesNotExist()

        // Nor is it asked about the same count when the case is watched once more
        tap("Edit")
        waitFor("Watching")
        tap("Watching")
        tap("Save")
        waitFor("Log check")
        app.onNodeWithText(askOne).assertDoesNotExist()
    }

    @Test
    fun staleTreatAgainOnACaseResolvedElsewhereDoesNotOpenALogOrShowASaveError() {
        watched()
        countNow(3)
        waitFor(askOne)
        runBlocking {
            store.put("pestCases", """{"id":"${ProblemRecords.thrips}","pest":"Thrips","startedOn":"${day(-30)}",
                "status":"Resolved","resolvedOn":"${day(0)}","scope":"Everywhere","intervalDays":7}""")
        }
        tap("Treat again")
        waitFor("Resolved")
        app.onNodeWithText("What you used").assertDoesNotExist()
        app.onNodeWithText("That wasn't saved. Try again.").assertDoesNotExist()
        app.onNodeWithText(askOne).assertDoesNotExist()
    }

    @Test
    fun theQuestionGoesAwayWithNotNowAndWithACountThatFoundNone() {
        watched()
        countNow(5)
        waitFor("There are new ones on the trap. Start treating again?")

        tap("Not now")
        app.waitForIdle()
        app.onNodeWithText("Treat again").assertDoesNotExist()

        countNow(5)
        app.waitForIdle()
        app.onNodeWithText("Treat again").assertDoesNotExist()
    }

    @Test
    fun aCaseThatIsTreatedIsNotAskedAbout() {
        watched("Active")
        countNow(5)
        app.waitForIdle()
        app.onNodeWithText("Treat again").assertDoesNotExist()
    }
}
