package app.stikling.shelves

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Use the real collection, both profile routes, history tile and full shelf photo. No media or account needed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryShelfRouteTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun id(n: Int) = "bbe40000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun row(kind: String, n: Int, body: JsonObjectBuilder.() -> Unit) =
        RawRecord.read(MainSpaces.collection, kind, buildJsonObject { put("id", id(n)); body() }.toString())

    @Before fun seed() { runBlocking {
        val records = mutableListOf(
            row("places", 2) { put("name", "Window shelf") },
            row("plants", 1) { put("nickname", "Plant Fern") },
            row("propagations", 1) { put("nickname", "Cutting Fern") },
            row("photos", 3) { put("subjectType", "Place"); put("subjectId", id(2)); put("takenAt", "2026-04-04T15:00:00Z") },
        )
        for ((i, type) in listOf("Plant", "Propagation").withIndex()) records += row("photoMarks", 4 + i) {
            put("subjectType", type); put("subjectId", id(1)); put("photoId", id(3))
            put("x", .1 + .6 * i); put("y", .4)
        }
        app.records.open().saveLocal(records)
    } }
    @After fun close() { runBlocking { app.records.close() } }

    private fun checkHistory(route: String, caller: String) {
        Restart(ui).show(app, listOf(route + ":" + id(1)))
        val photos = hasContentDescription("Open the shelf photo from", substring = true) and hasClickAction()
        ui.waitUntil(20_000) { ui.onAllNodesWithText(caller).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(photos)
        ui.onNodeWithText("In a shelf photo").assertExists()
        ui.onNode(photos).performClick()
        // The link opens this subject's dot, not the first mark with the same id.
        ui.waitUntil(20_000) { ui.onAllNodesWithText("Open").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Open").performScrollTo().performClick()
        ui.waitUntil(20_000) { ui.onAllNodesWithText(caller).fetchSemanticsNodes().isNotEmpty() }
        // Go back to the marked photo, then to the original profile/history.
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitUntil(20_000) { ui.onAllNodesWithText("Open").fetchSemanticsNodes().isNotEmpty() }
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitUntil(20_000) { ui.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(photos)
        ui.onNodeWithText("In a shelf photo").assertExists()
    }

    @Test fun plantHistoryOpensItsMarkAndReturnsToTheDiary() = checkHistory("plant", "Plant Fern")
    @Test fun cuttingHistoryOpensTheCuttingMarkWhenThePlantHasTheSameId() = checkHistory("propagation", "Cutting Fern")
}
