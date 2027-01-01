package app.stikling

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], qualifiers="en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MereNavigationControlTest {
    @get:Rule val app=createAndroidComposeRule<MainActivity>()
    private fun click(label: String) {
        val enabled=hasText(label) and hasClickAction() and isEnabled()
        app.waitUntil(15000){app.onAllNodes(enabled).fetchSemanticsNodes().isNotEmpty()}
        app.onNode(enabled).performScrollTo().performClick()
    }
    @Test fun sameTabReceiptActuallyOpensThePropagationList() {
        app.onNodeWithText("Propagate").performClick()
        click("Import")
        app.waitUntil(15000){app.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()}
        app.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("Name;Parent\nSynthetic fern;Synthetic parent")
        click("Use these cells")
        click("Next: check 1 propagation")
        click("Add 1 propagation")
        click("Go to propagations")
        app.waitForIdle()
        app.onNodeWithText("Go to propagations").assertDoesNotExist()
        app.waitUntil(15000){app.onAllNodesWithText("Synthetic fern").fetchSemanticsNodes().isNotEmpty()}
    }
}
