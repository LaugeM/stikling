package app.stikling.propagations

import androidx.activity.compose.setContent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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

    @Test
    fun theChoicesAreWhereTheyWereWhenTheSheetMakesRoomForTheStatusBarAgain() {
        var room by mutableStateOf(300.dp)
        var shown by mutableStateOf(true)
        lateinit var choices: ScrollState
        ui.activityRule.scenario.onActivity {
            it.setContent {
                choices = rememberChoicesScroll(shown)
                Column(Modifier.height(room).verticalScroll(if (shown) choices else rememberScrollState())) {
                    Spacer(Modifier.height(if (shown) 1000.dp else 100.dp))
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
        ui.runOnIdle { room = 300.dp }
        ui.waitUntil(5_000) { ui.runOnIdle { choices.value } == end }
    }
}
