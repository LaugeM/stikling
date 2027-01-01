package app.stikling.plants

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.core.model.LightLevel
import app.stikling.core.plants.ProfilePotWeights
import app.stikling.core.plants.ProfileLightFacts
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProfileCareFactsScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun readBothWarnings() {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        ProfilePotWeightLine(ProfilePotWeights(dry = 700, watered = 950, beforeRepot = true))
                        ProfileStandingLight(ProfileLightFacts(LightLevel.Low.ordinal, LightLevel.BrightIndirect.ordinal))
                    }
                }
            }
        }
        for (res in listOf(R.string.r22_pot_weight_title, R.string.r22_pot_weight_old, R.string.r22_profile_light,
            R.string.r22_profile_likes, R.string.r22_profile_light_darker)) {
            val label = ui.activity.getString(res)
            val layout = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(label, useUnmergedTree = true).performScrollTo().fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
            val text = layout.single()
            assertFalse("$label: height", text.didOverflowHeight)
            assertTrue("$label: no measured lines", text.lineCount > 0)
            for (line in 0 until text.lineCount) assertTrue("$label: line $line",
                text.getLineRight(line) - text.getLineLeft(line) <= text.size.width + 1)
        }
    }

    @Test @Config(qualifiers = "en-rGB-w320dp-h640dp", fontScale = 2.0f)
    fun unknownPreferenceIsNumericAndStillCompared() {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme { ProfileStandingLight(ProfileLightFacts(1, 91)) }
            }
        }
        ui.onNodeWithText("91", useUnmergedTree = true).assertExists()
        ui.onNodeWithText(ui.activity.getString(R.string.r22_profile_light_darker), useUnmergedTree = true).assertExists()
    }

    @Test @Config(qualifiers = "en-rGB-w320dp-h640dp", fontScale = 2.0f)
    fun bothWarningsWrapInEnglish() = readBothWarnings()

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun bothWarningsWrapInDanish() = readBothWarnings()
}
