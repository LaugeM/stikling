package app.stikling

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.account.AccountState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreScrollTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val menu = hasScrollAction() and hasAnyDescendant(hasText("More"))

    private fun waitForLoaded() {
        val application = app.activity.application as StiklingApplication
        app.waitUntil(10_000) {
            // A semantics query also lets Robolectric's paused main looper advance.
            app.onAllNodesWithText("More").fetchSemanticsNodes().isNotEmpty() &&
                application.sync.state.value.localLoaded &&
                application.account.state.value !is AccountState.Loading
        }
        app.settle()
    }

    private fun waitForText(text: String) {
        app.waitUntil(10_000) {
            app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        app.settle()
    }

    private fun waitForMenu() {
        app.waitUntil(10_000) {
            app.onAllNodes(menu).fetchSemanticsNodes().isNotEmpty()
        }
        app.settle()
    }

    private fun menuScrollPosition(): Float = app.onNode(menu).fetchSemanticsNode()
        .config[SemanticsProperties.VerticalScrollAxisRange].value()

    /** Opens a page from below the fold and returns the menu's exact offset before opening it. */
    private fun openLowPage(): Float {
        waitForLoaded()
        app.onNodeWithText("More").performClick()
        waitForMenu()
        app.onNodeWithText("Report a problem").performScrollTo()
        app.settle()
        val position = menuScrollPosition()
        assertTrue("The low row should require scrolling", position > 0f)
        app.onNodeWithText("Report a problem").performClick()
        waitForText("Open email draft")
        return position
    }

    @Test
    fun mapOfTheHomeReturnsToTheExactSamePlaceInMore() {
        waitForLoaded()
        app.onNodeWithText("More").performClick()
        waitForMenu()
        app.onNodeWithText("Map of the home").performScrollTo()
        app.settle()
        val before = menuScrollPosition()
        assertTrue("The Map row should be below the fold on this phone", before > 0f)
        app.onNodeWithText("Map of the home").performClick()
        waitForText("There are no rooms yet.")
        app.runOnUiThread { app.activity.onBackPressedDispatcher.onBackPressed() }
        waitForText("Shelf photos")
        assertMenuScrollPosition(before)
    }

    private fun pressBack() {
        app.runOnUiThread { app.activity.onBackPressedDispatcher.onBackPressed() }
        waitForMenu()
    }

    private fun assertMenuScrollPosition(expected: Float) {
        // Scroll restoration can finish after the menu's first composition.
        app.waitUntil(10_000) {
            app.onAllNodes(menu).fetchSemanticsNodes().singleOrNull()?.let { node ->
                node.config[SemanticsProperties.VerticalScrollAxisRange].value() == expected
            } == true
        }
        assertEquals(expected, menuScrollPosition(), 0f)
    }

    @Test
    fun movingFromMoreReturnsToTheSameMenuPositionEvenAfterRecreation() {
        waitForLoaded()
        app.onNodeWithText("More").performClick()
        waitForMenu()
        val title = app.activity.getString(R.string.r7_transfer_moving_rowtitle)
        app.onNodeWithText(title).performScrollTo()
        app.settle()
        val before = menuScrollPosition()
        assertTrue(before > 0f)
        app.onNodeWithText(title).performClick()
        waitForText(app.activity.getString(R.string.r7_transfer_moving_norooms))
        app.activityRule.scenario.recreate()
        waitForLoaded()
        waitForText(app.activity.getString(R.string.r7_transfer_moving_norooms))
        pressBack()
        assertMenuScrollPosition(before)
    }

    @Test
    fun crossesOpensFromMoreAndRestoresItsStackAndTheMenuOffset() {
        waitForLoaded()
        app.onNodeWithText("More").performClick()
        waitForMenu()
        val entry = app.onNodeWithText("Crosses and seeds")
        entry.performScrollTo()
        app.settle()
        val offset = menuScrollPosition()
        entry.performClick()
        waitForText(app.activity.getString(R.string.r7_cross_log_empty))
        app.onNodeWithText("Seed lots (0)").performScrollTo().performClick()
        waitForText(app.activity.getString(R.string.r7_cross_lots_empty))
        app.onNodeWithText("Pollen (0)").performScrollTo().performClick()
        waitForText(app.activity.getString(R.string.r7_cross_pollen_empty))
        app.activityRule.scenario.recreate()
        waitForText(app.activity.getString(R.string.r7_cross_pollen_empty))
        app.runOnUiThread { app.activity.onBackPressedDispatcher.onBackPressed() }
        waitForText(app.activity.getString(R.string.r7_cross_lots_empty))
        app.onNodeWithText("Cross log").performScrollTo().performClick()
        waitForText(app.activity.getString(R.string.r7_cross_log_empty))
        pressBack()
        assertMenuScrollPosition(offset)
    }

    @Test
    fun backFromALowPageKeepsTheExactMoreScrollPosition() {
        val position = openLowPage()

        pressBack()

        assertMenuScrollPosition(position)
    }

    @Test
    fun recreationOnALowPageThenBackKeepsTheExactMoreScrollPosition() {
        val position = openLowPage()

        app.activityRule.scenario.recreate()
        waitForLoaded()
        waitForText("Open email draft")
        pressBack()

        assertMenuScrollPosition(position)
    }

    @Test
    fun switchingToTodayThenMoreResetsTheMenuToTheTop() {
        openLowPage()

        app.onNodeWithText("Today").performClick()
        app.onNodeWithText("More").performClick()
        waitForMenu()

        assertMenuScrollPosition(0f)
    }
}
