package app.stikling

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
        app.openSettings("More", "Settings")
        val setting = app.onNodeWithText("System colours (Material You)")
        setting.performScrollTo().assertIsOff().performClick()
        setting.assertIsOn()
        app.activityRule.scenario.recreate()
        setting.performScrollTo().assertIsOn().performClick()
        setting.assertIsOff()
        app.activityRule.scenario.recreate()
        setting.assertIsOff()
    }

    @Test
    @Config(qualifiers = "da-rDK-w393dp-h852dp")
    fun usesDanishLabelsAndReturnsToMore() {
        app.openSettings("Mere", "Indstillinger")
        app.onNodeWithText("Systemfarver (Material You)").assertIsOff()
        app.onNodeWithText("Tilbage").performClick()
        app.onNodeWithText("Indstillinger").assertExists()
        app.onNodeWithText("Systemfarver (Material You)").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [30])
    fun olderAndroidShowsWhyItCannotEnableSystemColours() {
        app.openSettings("More", "Settings")
        app.onNodeWithText("System colours (Material You)").assertIsOff().assertIsNotEnabled()
        app.onNodeWithText("System colours require Android 12 or later.").assertExists()
    }
}
