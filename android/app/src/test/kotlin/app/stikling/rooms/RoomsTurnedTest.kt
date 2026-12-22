package app.stikling.rooms

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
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
class RoomsTurnedTest {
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

    private fun turn() {
        app.activityRule.scenario.recreate()
        app.waitForIdle()
    }

    @Test
    fun whatIsTypedStaysWhenThePhoneIsTurned() {
        tap("More")
        tap("Rooms", scroll = true)
        tap("Add a room")
        app.onNode(hasSetTextAction()).performTextInput("Living room")

        turn()
        app.onNode(hasSetTextAction()).assertTextContains("Living room")
        tap("Save")
        waitFor("Nothing stands here yet.")

        tap("About the room", scroll = true)
        tap("Add a note", scroll = true)
        app.onNode(hasSetTextAction()).performTextInput("Draught")

        turn()
        // The page is read again after the turn, and the box is back when it has been
        app.waitUntil(10_000) { app.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(hasSetTextAction()).performScrollTo().assertTextContains("Draught")
        tap("Save", scroll = true)
        app.waitUntil(10_000) { app.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        waitFor("Draught")

        turn()
        waitFor("Draught")
        app.onNodeWithText("Living room").assertExists()
    }
}
