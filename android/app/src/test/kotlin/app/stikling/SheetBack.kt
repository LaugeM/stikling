package app.stikling

import androidx.activity.ComponentDialog
import androidx.compose.ui.test.junit4.ComposeTestRule
import org.robolectric.shadows.ShadowDialog

/**
 * Back while a sheet or a question is open. Those are windows of their own, so the page behind never hears of it.
 * The main looper is paused under Robolectric, and the sheet the Back closes or the question it opens is drawn on
 * frames from it, so it is idled until the windows have stopped changing before anything is looked for again.
 */
internal fun ComposeTestRule.pressBackInSheet() {
    settle()
    val open = ShadowDialog.getShownDialogs().lastOrNull { it.isShowing } as? ComponentDialog
        ?: throw AssertionError("No sheet or question is open to take Back.")
    runOnUiThread { open.onBackPressedDispatcher.onBackPressed() }
    var windows = -1
    waitUntil("The sheet has answered the Back", 10_000) {
        settle()
        val showing = ShadowDialog.getShownDialogs().count { it.isShowing }
        val settled = showing == windows
        windows = showing
        settled
    }
}
