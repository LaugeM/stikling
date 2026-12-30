package app.stikling.pots

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.TextField
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.pressBackInSheet
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WickGuideTest {

    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private fun show() {
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    Column {
                        TextField("Pot name", {})
                        WickGuideLink()
                    }
                }
            }
        }
    }

    private fun waitFor(text: String) {
        app.waitUntil(10_000) {
            app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForGone(text: String) {
        app.waitUntil(10_000) {
            app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun theLinkOpensTheGuide() {
        show()
        waitFor("How wick watering works")
        app.onNodeWithText("How wick watering works").performClick()

        waitFor("Watering through a wick")
        app.onNodeWithText("Watering through a wick").assertIsDisplayed()
        app.onNodeWithText("Steps").assertExists()
    }

    @Test
    fun theMethodSwitchChangesTheFields() {
        show()
        app.onNodeWithText("How wick watering works").performClick()
        waitFor("Watering through a wick")

        // Soil is the default method
        waitFor("An ordinary potting mix stays too wet.")
        app.onNodeWithText("An ordinary potting mix stays too wet.", substring = true).assertExists()

        app.onNodeWithText("Semi-hydro").performScrollTo().performClick()

        waitFor("LECA alone wicks poorly")
        app.onNodeWithText("LECA alone wicks poorly", substring = true).assertExists()
        app.onNodeWithText("An ordinary potting mix stays too wet.", substring = true).assertDoesNotExist()
    }

    @Test
    fun dismissingTheSheetClosesIt() {
        show()
        app.onNodeWithText("Pot name").performClick().assertIsFocused()
        app.onNodeWithText("How wick watering works").performClick()
        waitFor("Watering through a wick")

        app.onNodeWithText("Back").performClick()
        waitForGone("Watering through a wick")
        app.onNodeWithText("Pot name").assertIsNotFocused()
        app.onNodeWithText("How wick watering works").assertIsDisplayed()
    }

    @Test
    fun backGoesToTheGuideBeforeWithItsMethodStillPicked() {
        show()
        app.onNodeWithText("How wick watering works").performClick()
        waitFor("Watering through a wick")
        app.onAllNodes(hasText("Semi-hydro") and hasClickAction()).onFirst().performScrollTo().performClick()
        val other = "Moving a plant to semi-hydro"
        app.onAllNodes(hasText(other) and hasClickAction()).onFirst().performScrollTo().performClick()
        // The guide on top links back to this one, so its title is there too
        waitForGone("In a wick pot the plant's pot stands above")

        app.pressBackInSheet()
        waitFor("In a wick pot the plant's pot stands above")
        app.onAllNodes(hasText("Semi-hydro") and hasClickAction()).onFirst().assertIsSelected()
    }
}
