package app.stikling.careintervals

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import app.stikling.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Turning the phone in the real app, with its own database, on a phone without an account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CareIntervalsTurnedTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private fun waitFor(text: String) {
        app.waitUntil(10_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(text: String, scroll: Boolean = false) {
        waitFor(text)
        val node = app.onNodeWithText(text)
        if (scroll) node.performScrollTo()
        node.performClick()
    }

    private fun field(label: String) = app.onNode(hasSetTextAction() and hasText(label))

    private fun notes() = app.onNodeWithContentDescription("Notes")

    private fun turn() {
        app.activityRule.scenario.recreate()
        app.waitForIdle()
    }

    @Test
    fun whatIsTypedAndPickedStaysWhenThePhoneIsTurned() {
        tap("More")
        tap("Care intervals", scroll = true)
        tap("Add an interval")
        tap("Pruned", scroll = true)
        field("Every").performScrollTo().performTextReplacement("5")
        notes().performScrollTo().performTextInput("Keep after turning")

        turn()

        app.waitUntil(10_000) { app.onAllNodesWithText("Keep after turning").fetchSemanticsNodes().isNotEmpty() }
        notes().performScrollTo().assertTextContains("Keep after turning")
        field("Every").performScrollTo().assertTextContains("5")
        app.onNodeWithText("Pruned").performScrollTo().assertIsSelected()

        // Save and read it back from the app's own database
        tap("All plants", scroll = true)
        tap("Add interval", scroll = true)
        waitFor("Every 5 weeks · All plants (0)")
        turn()
        waitFor("Every 5 weeks · All plants (0)")
    }
}
