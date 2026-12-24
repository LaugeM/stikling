package app.stikling.plants

import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.timeline.BringBackChoice
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w907dp-h412dp-land")
class PlantSheetsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @After
    fun closeStore() = runBlocking { (ui.activity.application as StiklingApplication).records.close() }

    /** Beside the keyboard there is no room for a button that stays in place on so low a screen. */
    @Test
    fun onAPhoneOnItsSideTheSaveButtonScrollsWithTheNote() {
        var note by mutableStateOf("")
        var saved = ""
        ui.runOnUiThread {
            ui.activity.setContent {
                StiklingTheme {
                    NoteSheet(note, null, LocalDate(2026, 12, 23), DiaryText(ui.activity.resources, "en"), busy = false, problem = null,
                        change = { text, _ -> note = text }, close = {}, bringBack = BringBackChoice(), changeBringBack = {}, submit = { saved = note })
                }
            }
        }

        ui.onNode(hasSetTextAction() and hasText("What did you see?")).performTextInput("A new leaf")
        ui.onNodeWithText("Add note").performScrollTo().assertIsDisplayed().performClick()

        ui.runOnIdle { assertEquals("A new leaf", saved) }
    }
}
