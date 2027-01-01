package app.stikling.plants

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.reachItem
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

/** Use the real collection tabs and profile routes; the link goes to the oldest, not the direct parent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfileGenerationScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun id(n: Int) = "abcd0000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun seed() = runBlocking {
        fun row(kind: String, n: Int, name: String, parent: Int? = null): RawRecord {
            val link = parent?.let { ""","parentPlantId":"${id(it)}"""" }.orEmpty()
            return RawRecord.read(MainSpaces.collection, kind, """{"id":"${id(n)}","nickname":"$name"$link}""")
        }
        app.records.open().saveLocal(listOf(
            row("plants", 1, "A little fern", 2), row("plants", 2, "Bigger fern", 3),
            row("plants", 3, "Window fern"), row("propagations", 4, "Fern cutting", 1),
        ))
    }
    private fun waitFor(label: String) = ui.waitUntil(10_000) {
        ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
    @After fun close() = runBlocking { app.records.close() }

    @Test fun plantShowsItsGenerationAndItsFamilyLinkOpensTheOldestPlant() {
        seed()
        ui.onNodeWithText("Plants").performClick()
        waitFor("A little fern")
        ui.onNodeWithText("A little fern").performClick()
        waitFor("2nd generation")
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("about")
        ui.onNodeWithText(ui.activity.getString(R.string.plant_page_about)).performScrollTo().performClick()
        ui.onNodeWithText("2nd generation from Window fern").performScrollTo().performClick()
        waitFor("Window fern")
        ui.onNodeWithText("2nd generation").assertDoesNotExist()
    }

    @Test fun cuttingCountsItsParentAndOpensTheSameOldestPlantFromDetails() {
        seed()
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Fern cutting")
        ui.onNodeWithText("Fern cutting").performClick()
        waitFor("3rd generation")
        ui.reachItem("generation", 10_000)
        ui.onNodeWithText("3rd generation from Window fern").performScrollTo().assertIsDisplayed().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("Window fern")
        ui.onNodeWithText("3rd generation").assertDoesNotExist()
    }
}
