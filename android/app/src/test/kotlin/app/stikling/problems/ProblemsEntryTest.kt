package app.stikling.problems

import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.problems.ProblemRecords.collection
import app.stikling.today.TodayRecords.put
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The ways into pests and problems, in the whole app with its own store. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProblemsEntryTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application = RuntimeEnvironment.getApplication() as StiklingApplication

    @After
    fun closeTheStore() = runBlocking { application.records.close() }

    /** Saves the made-up collection and brings the app up again, so Today reads it. */
    private fun seed() {
        runBlocking { application.records.open().collection() }
        app.activityRule.scenario.recreate()
    }

    private fun waitFor(text: String) {
        app.waitUntil(20_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForRow(words: String) {
        app.waitUntil(20_000) {
            app.onAllNodesWithContentDescription(words, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** The button is further down the plant's page than the first screen. */
    private fun reportFromThePlant() {
        app.waitUntil(20_000) { app.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Something's wrong"))
        app.onNodeWithText("Something's wrong").performClick()
    }

    private fun tap(text: String) = app.onNodeWithText(text).performScrollTo().performClick()

    @Test
    fun aCaseOnTodayOpensAndBackReturnsToToday() {
        seed()
        waitForRow("Thrips")

        app.onNodeWithContentDescription("Thrips", substring = true).performClick()
        waitFor("Delete case")

        tap("Back")
        waitForRow("Thrips")
    }

    @Test
    fun aRestoredCaseWithEmptyPlantSlotsCanBeOpenedFromMore() {
        runBlocking {
            val store = application.records.open()
            store.collection()
            store.put("pestCases", """{"id":"${ProblemRecords.thrips}","pest":"Thrips","startedOn":"2026-03-01",
                "scope":"PickedPlants","plantIds":[null,"${ProblemRecords.fig}"],"foundOnPlantIds":null,"planSteps":null,
                "notes":"Look on the underside"}""")
        }
        app.activityRule.scenario.recreate()
        app.onNodeWithText("More").performClick()
        tap("Pests and problems")
        waitFor("Thrips")
        tap("Thrips")
        waitFor("Look on the underside")
    }

    @Test
    fun whatIsTypedOnACaseFormSurvivesTurningThePhone() {
        seed()
        app.onNodeWithText("More").performClick()
        tap("Pests and problems")
        waitFor("Thrips")
        tap("Thrips")
        waitFor("Delete case")
        tap("Log treatment")
        waitFor("What you used")
        app.onNodeWithText("What you used").performScrollTo().performTextInput("Soap spray")

        app.activityRule.scenario.recreate()

        waitFor("Soap spray")
        tap("Back")
        waitFor("Leave without saving?")
        app.onNodeWithText("Leave").performClick()
        waitFor("Delete case")
        tap("Back")
        waitFor("Pests and problems")
        app.onNodeWithText("Resolved (1)").assertExists()
    }

    @Test
    fun whatIsTypedIsStillThereAfterALookInTheSearch() {
        seed()
        app.onNodeWithText("More").performClick()
        tap("Pests and problems")
        waitFor("Thrips")
        tap("Thrips")
        waitFor("Delete case")
        tap("Log treatment")
        waitFor("What you used")
        app.onNodeWithText("What you used").performScrollTo().performTextInput("Soap spray")

        app.onNodeWithContentDescription(app.activity.getString(R.string.search_open)).performClick()
        app.onNodeWithContentDescription(app.activity.getString(R.string.search_close)).performClick()

        waitFor("Soap spray")
    }

    @Test
    fun aPlantsPageCanSayThatSomethingIsWrong() {
        seed()
        app.onNodeWithText("Plants").performClick()
        waitFor("Fig")
        app.onNodeWithText("Fig").performClick()
        reportFromThePlant()
        waitFor("What do you see?")

        tap("Back")
        app.waitUntil(20_000) { app.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun theRowsOnAPlantsPageOpenItsProblemAndItsCase() {
        seed()
        app.onNodeWithText("Plants").performClick()
        waitFor("Fern")
        app.onNodeWithText("Fern").performClick()
        waitFor("Yellow leaves")
        app.onNodeWithText("Yellow leaves").performClick()
        waitFor("What happened")

        // The plant's page opened from the problem leads on to the case, and Back goes the same way again
        tap("Fern")
        waitFor("Thrips")
        app.onNodeWithText("Thrips").performClick()
        waitFor("Delete case")
        tap("Back")
        waitFor("Thrips")
        app.onNodeWithContentDescription("Back").performClick()
        waitFor("What happened")
    }

    @Test
    fun aProblemsPlantNameOpensThePlantAndBackReturnsToTheProblem() {
        seed()
        app.onNodeWithText("More").performClick()
        tap("Pests and problems")
        waitFor("Thrips")
        // The whole app reads the real clock, so the number of days is not fixed here
        app.onNodeWithText("Yellow leaves", substring = true).performScrollTo().performClick()
        waitFor("What happened")

        tap("Fern")
        // The plant's page has an arrow for its way back, not a word
        app.waitUntil(20_000) { app.onAllNodesWithContentDescription("Back").fetchSemanticsNodes().isNotEmpty() }

        app.onNodeWithContentDescription("Back").performClick()
        waitFor("What happened")
    }
}
