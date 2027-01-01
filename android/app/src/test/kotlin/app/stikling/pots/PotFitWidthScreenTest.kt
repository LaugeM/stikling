package app.stikling.pots

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The real More → Pots → Does it fit? route, with only local, invented pots. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PotFitWidthScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After fun closeStore() = runBlocking { app.records.close() }

    private fun waitFor(matcher: SemanticsMatcher) = ui.waitUntil(10_000) {
        ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }

    private fun tap(id: Int) {
        val button = hasText(app.getString(id)) and hasClickAction()
        waitFor(button)
        ui.onNode(button).performScrollTo().performClick()
    }

    private fun exercise(error: String, belowZero: String, spare: String) {
        val space = MainSpaces.collection
        val pots = listOf(
            """{"id":"abcdef00-1234-4567-89ab-000000000001","name":"Small","group":"Inner","topCm":4}""",
            """{"id":"abcdef00-1234-4567-89ab-000000000002","name":"Bowl","group":"Outer","topCm":10}""",
        ).map { RawRecord.read(space, "pots", it) }
        runBlocking { app.records.open().saveLocal(pots) }
        app.collectionView.value = CollectionView(space, revision = System.nanoTime())
        ui.waitUntil(10_000) { app.sync.state.value.active?.space == space }
        ui.onNodeWithText(app.getString(R.string.more)).performClick()
        tap(R.string.pots_title)
        tap(R.string.pots_pot_fit_link)
        tap(R.string.pot_fit_type_width)

        val box = hasSetTextAction() and hasText(app.getString(R.string.pots_across_top, "cm"))
        fun type(value: String) = ui.onNode(box).performScrollTo().performTextReplacement(value)
        fun assertRefused(value: String, message: String) {
            ui.onNode(box).assertTextContains(value).assert(
                SemanticsMatcher.expectValue(SemanticsProperties.Error, message))
            val line = ui.onNodeWithText(message, useUnmergedTree = true)
            line.performScrollTo().assertIsDisplayed().assert(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            val layouts = mutableListOf<TextLayoutResult>()
            line.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            val layout = layouts.single()
            assertFalse(layout.didOverflowHeight)
            assertTrue(layout.lineCount > 0)
            for (i in 0 until layout.lineCount) {
                assertFalse(layout.isLineEllipsized(i))
                assertTrue(layout.getLineRight(i) - layout.getLineLeft(i) <= layout.size.width + 1)
            }
            ui.onNodeWithText(spare, substring = true).assertExists()
        }

        type("8,5")
        waitFor(hasText(spare, substring = true))
        type("8x")
        assertRefused("8x", error)
        ui.activityRule.scenario.recreate()
        waitFor(box)
        assertRefused("8x", error)
        type("-1")
        assertRefused("-1", belowZero)
        type("11.0")
        waitFor(hasText(app.getString(R.string.pot_fit_too_narrow)))
        ui.onNodeWithText(belowZero).assertDoesNotExist()
        type("")
        ui.onNodeWithText(app.getString(R.string.pot_fit_too_narrow)).assertDoesNotExist()
        // Comparing sizes must not modify the collection.
        val after = runBlocking { app.records.open().list(space, "pots") }
        assertEquals(pots.associate { it.key to it.data }, after.associate { it.key to it.data })
    }

    @Test fun aMistypedWidthHasAnErrorWithoutLosingTheComparison() =
        exercise("Enter a number using a decimal point or comma.", "Enter 0 or more.", "1.5 cm to spare")

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2f)
    fun theDanishWidthAndItsErrorSurviveRecreationAtDoubleTextSize() =
        exercise("Skriv et tal med komma eller punktum.", "Skriv 0 eller derover.", "1,5 cm til overs")
}
