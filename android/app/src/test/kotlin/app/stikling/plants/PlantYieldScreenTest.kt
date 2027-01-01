package app.stikling.plants

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The actual private plant route with synthetic collection rows; no sign-in, network or sharing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantYieldScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val mother = "af000000-0000-4000-8000-000000000001"
    private val child = "af000000-0000-4000-8000-000000000002"

    private fun open(cost: Boolean, fontScale: Float) {
        val app = ui.activity.application as StiklingApplication
        val active = ActiveRecords()
        val field = "af000000-0000-4000-8000-000000000003"
        val price = if (cost) ""","pricePaid":11.25""" else ""
        runBlocking {
            app.records.open().saveLocal(listOf(
                RawRecord.read(active.space, "ownFields", """{"id":"$field","name":"Source","kind":"Text","isLink":true}"""),
                RawRecord.read(active.space, "plants", """{"id":"$mother","nickname":"Synthetic fern","ownFields":{"$field":"https://www.example.test/"}$price}"""),
                RawRecord.read(active.space, "plants", """{"id":"$child","parentPlantId":"$mother","status":"Sold","soldPrice":20.5}"""),
            ))
        }
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                        PlantPageRoute(app, mother, active, 0L, PlantLinks({}, R.string.plants_back, {}, {}, {}))
                    }
                }
            }
        }
        ui.waitUntil(20_000) { ui.onAllNodesWithText("Synthetic fern").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("about")
        ui.onNode(hasText(app.getString(R.string.plant_page_about)) and hasClickAction()).performClick()
    }

    @Test
    fun incomeStaysReadOnlyAlongsideAClickableField() {
        open(cost = false, fontScale = 1f)
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Brought in 20.5"))
        ui.onNodeWithText("Brought in 20.5").assertIsDisplayed().assertHasNoClickAction()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("example.test"))
        ui.onNodeWithText("example.test").assertIsDisplayed().assertHasClickAction()
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h800dp")
    fun costAndIncomeAreOneReadableDanishSentenceAtDoubleTextSize() {
        open(cost = true, fontScale = 2f)
        val label = "Kostede 11,25 · har indbragt 20,5"
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
        ui.onNodeWithText(label).assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get ->
            val results = mutableListOf<TextLayoutResult>()
            assertTrue(get(results))
            val text = results.single()
            assertFalse(text.didOverflowHeight)
            assertFalse((0 until text.lineCount).any { text.isLineEllipsized(it) || text.getLineRight(it) > text.size.width + 1 })
        }
    }
}
