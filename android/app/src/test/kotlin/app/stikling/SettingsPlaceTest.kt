package app.stikling

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A page of settings keeps its place when it comes back before its settings are read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsPlaceTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private var shown by mutableStateOf(true)
    private var settings by mutableIntStateOf(60)

    /** Scrolls down, and brings the page back from what it saved with only [first] of its settings. */
    private fun comeBackWith(first: Int) {
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    val saved = rememberSaveableStateHolder()
                    if (shown) saved.SaveableStateProvider("settings") {
                        SettingsPage { for (n in 0 until settings) Text("Setting $n", Modifier.height(60.dp)) }
                    }
                }
            }
        }
        app.onNodeWithText("Setting 40").performScrollTo().assertIsDisplayed()
        app.runOnIdle { shown = false }
        app.runOnIdle {
            settings = first
            shown = true
        }
        app.waitForIdle()
        app.onNodeWithText("Setting 40").assertDoesNotExist()
    }

    private fun readTheRest() {
        app.runOnIdle { settings = 60 }
        app.waitForIdle()
    }

    @Test
    fun goesBackToItsPlaceWhenTheSettingsAreRead() {
        comeBackWith(2)
        app.runOnIdle { settings = 20 }
        readTheRest()
        app.onNodeWithText("Setting 40").assertIsDisplayed()
    }

    @Test
    fun staysStillAfterATouch() {
        comeBackWith(2)
        app.onNodeWithText("Setting 1").performTouchInput { click() }
        readTheRest()
        app.onNodeWithText("Setting 1").assertIsDisplayed()
        app.onNodeWithText("Setting 40").assertIsNotDisplayed()
    }

    @Test
    fun staysWhereThePersonHasScrolledTo() {
        comeBackWith(20)
        app.onRoot().performTouchInput { swipeDown() }
        readTheRest()
        app.onNodeWithText("Setting 40").assertIsNotDisplayed()
    }
}
