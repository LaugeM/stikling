package app.stikling.round

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnePlantScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val calls = mutableListOf<String>()
    private val actions = object : OnePlantActions {
        override fun lookedOver() { calls += "lookedOver" }
        override fun water() { calls += "water" }
        override fun oneMore() { calls += "oneMore" }
    }

    private fun showing(canLookOver: Boolean) = OnePlantUi.Showing(
        key = "p", name = "Fern", italicName = false, species = null, place = "Kitchen", flag = "Drooping",
        canLookOver = canLookOver, lookedOver = false, watered = false, waterLabel = "Watered", busy = false,
        status = null, description = "Fern, Kitchen",
    )

    private fun show(state: OnePlantUi) {
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { OnePlantScreen(state, actions, onClose = {}) } }
        }
    }

    @Test
    fun anEditorCanLookOverAndWater() {
        show(showing(canLookOver = true))

        app.onNodeWithText("Looked over").assertIsDisplayed().performClick()
        app.onNodeWithText("Watered").assertIsDisplayed().performClick()

        assertEquals(listOf("lookedOver", "water"), calls)
    }

    @Test
    fun aHelperIsNotOfferedLookedOverButCanStillWater() {
        show(showing(canLookOver = false))

        app.onNodeWithContentDescription("Fern, Kitchen").assertIsDisplayed()
        app.onNodeWithText("Looked over").assertDoesNotExist()
        app.onNodeWithText("Watered").assertIsDisplayed().performClick()
        assertEquals(listOf("water"), calls)
    }
}
