package app.stikling.propagations

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real Propagate list → selected batch, including Android's packaged local first-roots.json. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FirstRootIntervalRouteTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    @After fun closeStore() = runBlocking { app.records.close() }

    private fun id(n: Int) = "cf000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun record(n: Int, fields: String) = RawRecord.read(MainSpaces.collection, "propagations",
        """{"id":"${id(n)}","startedOn":"2026-03-01",$fields}""")
    private fun seed(vararg rows: RawRecord) {
        runBlocking { app.records.open().saveLocal(rows.toList()) }
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Search propagations")
    }
    private fun waitFor(label: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun open(n: Int, nickname: String) {
        ui.onNode(hasScrollToIndexAction()).performScrollToKey(id(n))
        ui.onNodeWithText(nickname).performClick()
        waitFor("Synthetic page $n")
    }

    @Test fun publishedFirstRootsAndAttributionAreScopedToTheSelectedProfile() {
        seed(record(1, """"nickname":"Window cutting","genus":"Monstera","species":"deliciosa","notes":"Synthetic page 1""""),
            record(2, """"nickname":"Trial cutting","genus":"Testus","species":"nova","notes":"Synthetic page 2""""))
        open(1, "Window cutting")
        val estimate = app.getString(R.string.batch_roots_published, 14, 21)
        waitFor(estimate)
        ui.onNodeWithText(app.getString(R.string.batch_roots_source, "Planet Houseplant")).assertHasClickAction()
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("Search propagations")
        open(2, "Trial cutting")
        ui.onNodeWithText(estimate).assertDoesNotExist()
        ui.onNodeWithText("Planet Houseplant", substring = true).assertDoesNotExist()
    }

    @Test fun finishedBatchesOutOfTheActiveListGiveThePersonalIntervalInsteadOfPublishedFirstRoots() {
        val earlier = (2..4).map { record(it, """"stage":"Done","rootedOn":"2026-03-08","firstRootOn":"2026-03-02"""") }
        seed(record(1, """"nickname":"Window cutting","genus":"Monstera","species":"deliciosa","notes":"Synthetic page 1""""), *earlier.toTypedArray())
        open(1, "Window cutting")
        waitFor("Day 7. 3 of your 3 earlier batches reached “Rooted” then.")
        ui.onNodeWithText(app.getString(R.string.batch_roots_published, 14, 21)).assertDoesNotExist()
    }
}
