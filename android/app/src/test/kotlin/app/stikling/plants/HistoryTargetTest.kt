package app.stikling.plants

import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stikling.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HistoryTargetTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun whatIsOpenInAnEntryStaysOpenWhenTheMarkComesAndGoes() {
        var hit by mutableStateOf<HistoryHit?>(null)
        ui.activityRule.scenario.onActivity { it.setContent {
            HistoryTarget("entry", hit) {
                var open by remember { mutableStateOf(false) }
                Text(if (open) "Open" else "Closed", Modifier.clickable { open = true })
            }
        } }
        ui.onNodeWithText("Closed").performClick()
        ui.onNodeWithText("Open").assertExists()
        hit = HistoryHit("entry")
        ui.onNodeWithText("Open").assertExists()
        hit = null
        ui.onNodeWithText("Open").assertExists()
    }
}
