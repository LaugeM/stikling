package app.stikling.plants

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.core.plants.PlantDisplay
import app.stikling.core.plants.PlantSort
import app.stikling.core.storage.MainSpaces
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantListSwapScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    @After fun close() = runBlocking { app.records.close() }

    private fun seed(total: Int, grouped: Boolean = false) {
        if (grouped) app.getSharedPreferences("plant-list", Context.MODE_PRIVATE).edit()
            .putString(space.id, Json.encodeToString(PlantDisplay(sort = PlantSort.Genus))).apply()
        val rows = (1..total).map { n ->
            val row = buildJsonObject {
                put("id", id(n)); put("nickname", if (n == total) "Zebra plant" else "Fern $n")
                put("genus", if (n == total) "Zamia" else "Adiantum")
                if (n == 1) put("count", 3)
            }
            record("plants", row.toString(), space)
        }
        runBlocking { app.records.open().saveLocal(rows) }
        ui.onNodeWithText("Plants").performClick()
        ui.waitUntil("Shows plant list", 10_000) { ui.onAllNodesWithText("Select").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun dictionaryStripJumpsToTheCountedGenusHeading() {
        seed(30, grouped = true)
        val strip = ui.onNodeWithTag("letters")
        strip.performScrollToKey('B')
        ui.onNodeWithContentDescription("Go to B").assertIsNotEnabled()
        strip.performScrollToKey('Z')
        ui.onNodeWithContentDescription("Go to Z").performClick()
        ui.onNode(hasText("Zamia") and hasText("1") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assertIsDisplayed()
        ui.onNodeWithText("Zebra plant").assertIsDisplayed()
        strip.performScrollToKey('A')
        ui.onNodeWithContentDescription("Go to A").performClick()
        ui.onNode(hasText("Adiantum") and hasText("31") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assertIsDisplayed()
    }

    @Test fun offerAndClearBothPlantsFromTheExistingSelectionBar() {
        seed(2)
        for ((option, receipt) in listOf(
            "Cuttings to spare" to "Marked 2 plants as cuttings to spare.",
            "Not offered" to "Marked 2 plants as not offered.",
        )) {
            ui.onNodeWithText("Select").performClick()
            ui.onNodeWithText("Select all shown").performClick()
            ui.onNodeWithText("Actions for selected plants (2)").performClick()
            ui.onNodeWithText("For swap").performScrollTo().performClick()
            ui.onNodeWithText("Offer 2 plants for swap").assertIsDisplayed()
            ui.onNodeWithText(option).performScrollTo().performClick()
            ui.waitUntil("Shows bulk receipt", 10_000) { ui.onAllNodesWithText(receipt).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(receipt).assertIsDisplayed()
        }
    }
}
