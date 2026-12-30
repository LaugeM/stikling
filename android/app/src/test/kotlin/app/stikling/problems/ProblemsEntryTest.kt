package app.stikling.problems

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.hasClickAction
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
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.awaitUiSignal
import app.stikling.Restart
import app.stikling.StiklingApp
import app.stikling.SyncStatus
import app.stikling.account.Login
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.today.TodayUi
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.problems.ProblemRecords.collection
import app.stikling.today.TodayRecords.put
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    fun moreCountsCasesAndProblemsInOneRowThatOpensTheList() {
        seed() // one active case, one resolved case, one open problem
        app.onNodeWithText("More").performClick()
        waitFor("2 open")
        val row = hasText("Pests and problems") and hasText("2 open") and hasClickAction()
        app.onNode(row).performScrollTo().performClick()
        waitFor("Thrips")
        app.onNodeWithText("Resolved (1)").assertExists()
    }

    @Test
    fun allFourMembershipsCanReadTheBadgeButNoBadgeWithoutMatchingAccess() {
        val person = ProblemRecords.fern
        val collection = ProblemRecords.room
        val login = Login(person)
        val owner = Membership(collection, "Window", CollectionRole.Editor, managesPeople = true, isOwner = true)
        fun status(m: Membership) = SyncStatus(signedIn = true, localLoaded = true,
            active = ActiveRecords(login, person, collection, m.role), memberships = listOf(m))
        val current = mutableStateOf(status(owner))
        val view = CollectionView(checkNotNull(current.value.active).space)
        runBlocking {
            application.records.open().saveLocal(listOf(RawRecord.read(view.space, "pestCases",
                """{"id":"${ProblemRecords.thrips}","status":"Active"}""")))
        }
        Restart(app).show {
            StiklingApp(application.account, TodayUi.Loading, current.value, {}, view, plants = { _, _ -> },
                onStartRound = {}, systemColours = false, systemColoursAvailable = false, onSystemColoursChanged = {})
        }
        app.onNodeWithText("More").performClick()
        val row = hasText("Pests and problems") and hasText("1 open") and hasClickAction()
        for (m in listOf(owner) + CollectionRole.entries.map { Membership(collection, "Window", it) }) {
            app.runOnIdle { current.value = status(m) }
            waitFor("1 open")
            app.onNode(row).performScrollTo().assertExists()
        }
        // Access can change one frame before the collection flow. No last number from that space.
        app.runOnIdle { current.value = current.value.copy(active = null) }
        app.onNodeWithText("1 open").assertDoesNotExist()
        app.onNodeWithText("Pests and problems").assertExists()
    }

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun aSecondCollectionNeverShowsTheFirstCountWhileItsReadIsPending() {
        val first = MainSpaces.collection
        val other = RecordSpace(RecordOwner.Collection, "other")
        val store = runBlocking { application.records.open() }
        val raw = RawRecord.read(other, "pestCases", """{"id":"${ProblemRecords.thrips}","status":"Monitoring","future":42}""")
        runBlocking { store.collection(); store.saveLocal(listOf(raw)) }
        val view = mutableStateOf<CollectionView?>(CollectionView(first))
        val reading = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        app.activityRule.scenario.onActivity {
            it.setContent {
                val shown = view.value
                StiklingTheme {
                    PestsRow(shown, {
                        if (shown?.space == other) { reading.complete(Unit); release.await() }
                        store
                    }) {}
                }
            }
        }
        waitFor("2 i gang")
        for (label in listOf("Skadedyr og problemer", "2 i gang")) {
            val layout = mutableListOf<TextLayoutResult>()
            app.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
            val text = layout.single()
            assertFalse(text.didOverflowHeight)
            assertTrue(text.lineCount > 0)
            for (line in 0 until text.lineCount) {
                assertFalse(text.isLineEllipsized(line))
                assertTrue(text.getLineRight(line) - text.getLineLeft(line) <= text.size.width + 1)
            }
        }
        try {
            app.runOnIdle { view.value = CollectionView(other) }
            // runOnIdle changes snapshot state after synchronising, not before. Deliver the
            // pending composition on Robolectric's main looper before polling a background
            // signal: the signal alone does not read or synchronise the new composition.
            app.waitForIdle()
            app.onNodeWithText("2 i gang").assertDoesNotExist()
            app.awaitUiSignal("Reading the other collection", 10_000) { reading.isCompleted }
            app.onNodeWithText("Skadedyr og problemer").assertExists()
            app.onNodeWithText("2 i gang").assertDoesNotExist()
        } finally { release.complete(Unit) }
        waitFor("1 i gang")
        assertEquals(raw, runBlocking { store.find(raw.key) })
        app.runOnIdle { view.value = null }
        app.onNodeWithText("1 i gang").assertDoesNotExist()
        app.onNodeWithText("Skadedyr og problemer").assertExists()
    }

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
