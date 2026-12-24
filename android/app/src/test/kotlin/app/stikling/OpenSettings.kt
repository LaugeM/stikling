package app.stikling

import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo

/** Opens More and scrolls to Settings, leaving whatever waiting the test needs next to the caller. */
internal fun ComposeTestRule.openSettings(more: String = "More", settings: String = "Settings") {
    onNodeWithText(more).performClick()
    onNodeWithText(settings).performScrollTo().performClick()
}
