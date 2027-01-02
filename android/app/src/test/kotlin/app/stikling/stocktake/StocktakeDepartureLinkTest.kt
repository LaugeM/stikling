package app.stikling.stocktake

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StocktakeDepartureLinkTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private fun await(node: SemanticsMatcher) {
        ui.waitUntil(15_000) { ui.onAllNodes(node).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun tap(text: String) {
        val button = hasText(text) and hasClickAction()
        await(button)
        ui.onAllNodes(button).onLast().performScrollTo().performClick()
    }
    @Test fun openingThePlantFromTheDepartureSheetAndReturningDoesNotLoseTheBuyerOrSaveThePlant() {
        val id = "c0000000-0000-4000-8000-000000000033"
        runBlocking {
            app.records.open().saveLocal(listOf(RawRecord.read(space, "plants",
                """{"id":"$id","nickname":"Example mint"}""")))
        }
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { StocktakeScreen(CollectionView(space), ActiveRecords(), back = {}) } }
        }
        tap("See results")
        tap("Mark as gone")
        tap("Sold")
        val buyer = app.getString(R.string.plant_form_optional, app.getString(R.string.plant_form_gone_bought))
        val field = hasSetTextAction() and hasText(buyer)
        ui.onNode(field).performScrollTo().performTextInput("Example recipient")
        tap("Example mint")
        await(hasContentDescription("More about this plant"))
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        await(field and hasText("Example recipient"))
        assertTrue(runBlocking { app.records.open().list(space, "timeline").isEmpty() })
    }
    @After fun close() = runBlocking { app.records.close() }
}
