package app.stikling.propagations

import androidx.activity.compose.setContent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChoicesScrollTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @After
    fun closeStore() = runBlocking { (ui.activity.application as StiklingApplication).records.close() }

    private var room by mutableStateOf(300.dp)
    private var length by mutableStateOf(1000.dp)
    private var shown by mutableStateOf(true)
    private lateinit var choices: ScrollState

    /** Goes to the end of the choices, to a form and back, where they can't scroll as far at first. Gives where the end was. */
    private fun backFromAForm(): Int {
        ui.activityRule.scenario.onActivity {
            it.setContent {
                val scroll = rememberChoicesScroll(shown)
                choices = scroll.state
                Column(Modifier.testTag("choices").height(room).then(scroll.touches).verticalScroll(if (shown) choices else rememberScrollState())) {
                    Spacer(Modifier.height(if (shown) length else 100.dp))
                }
            }
        }
        ui.runOnIdle { choices.dispatchRawDelta(10_000f) }
        val end = ui.runOnIdle { choices.value }
        assertTrue(end > 0)
        ui.runOnIdle { shown = false }
        ui.waitForIdle()

        // On the way back the sheet has no padding for the status bar at first
        ui.runOnIdle {
            room = 340.dp
            shown = true
        }
        ui.runOnIdle { assertTrue(choices.value < end) }
        return end
    }

    @Test
    fun theChoicesAreWhereTheyWereWhenTheSheetMakesRoomForTheStatusBarAgain() {
        val end = backFromAForm()
        ui.runOnIdle { room = 300.dp }
        ui.waitUntil(5_000) { ui.runOnIdle { choices.value } == end }

        // They are there, so what is opened further up moves nothing
        ui.runOnIdle { choices.dispatchRawDelta(-100f) }
        val at = ui.runOnIdle { choices.value }
        ui.runOnIdle { length = 1200.dp }
        ui.runOnIdle { assertEquals(at, choices.value) }
    }

    @Test
    fun choicesThatWereScrolledMeanwhileStayWhenALineIsOpened() {
        backFromAForm()
        ui.runOnIdle { choices.dispatchRawDelta(-100f) }
        val at = ui.runOnIdle { choices.value }
        ui.runOnIdle { length = 1200.dp }
        ui.runOnIdle { assertEquals(at, choices.value) }
    }

    @Test
    fun choicesThatWereTouchedStayWhenThatOpensALine() {
        backFromAForm()
        val at = ui.runOnIdle { choices.value }
        ui.onNodeWithTag("choices").performTouchInput { click() }
        ui.runOnIdle { length = 1200.dp }
        ui.runOnIdle { assertEquals(at, choices.value) }
    }
}
