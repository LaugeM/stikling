package app.stikling

import androidx.activity.ComponentDialog
import androidx.compose.ui.test.junit4.ComposeTestRule
import org.robolectric.shadows.ShadowDialog

/** Back while a sheet or a question is open. Those are windows of their own, so the page behind never hears of it. */
internal fun ComposeTestRule.pressBackInSheet() {
    waitForIdle()
    runOnUiThread { (ShadowDialog.getShownDialogs().last { it.isShowing } as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
    waitForIdle()
}
