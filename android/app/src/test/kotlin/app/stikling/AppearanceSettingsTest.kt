package app.stikling

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w393dp-h852dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppearanceSettingsTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test
    fun startsOffAndKeepsBothChangesAfterActivityRecreation() {
        openSettings("More", "Settings")
        val setting = app.onNodeWithText("System colours (Material You)")
        setting.assertIsOff().performClick()
        setting.assertIsOn()
        app.activityRule.scenario.recreate()
        setting.assertIsOn().performClick()
        setting.assertIsOff()
        app.activityRule.scenario.recreate()
        setting.assertIsOff()
    }

    @Test
    @Config(qualifiers = "da-rDK-w393dp-h852dp")
    fun usesDanishLabelsAndReturnsToMore() {
        openSettings("Mere", "Indstillinger")
        app.onNodeWithText("Systemfarver (Material You)").assertIsOff()
        app.onNodeWithText("Tilbage").performClick()
        app.onNodeWithText("Indstillinger").assertExists()
        app.onNodeWithText("Systemfarver (Material You)").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [30])
    fun olderAndroidShowsWhyItCannotEnableSystemColours() {
        openSettings("More", "Settings")
        app.onNodeWithText("System colours (Material You)").assertIsOff().assertIsNotEnabled()
        app.onNodeWithText("System colours require Android 12 or later.").assertExists()
    }

    private fun openSettings(more: String, settings: String) {
        // The navigation item and the page heading both use the same label after this click.
        app.onNodeWithText(more).performClick()
        app.onNodeWithText(settings).performScrollTo().performClick()
    }
}
