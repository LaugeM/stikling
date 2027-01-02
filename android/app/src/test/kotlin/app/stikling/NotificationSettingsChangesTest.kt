package app.stikling

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stikling.core.settings.ClockStyle
import app.stikling.core.model.NotifyDays
import app.stikling.core.model.Weekday
import app.stikling.reminders.ReminderController
import app.stikling.reminders.ReminderPreferences
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What happens when the notification settings are changed faster than they are saved, and the time menu. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "en-rGB-w393dp-h852dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotificationSettingsChangesTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    /** Waits for every change the model started, so none is still saving. */
    private fun settled(model: NotificationSettingsViewModel) = app.waitUntil(5_000) {
        shadowOf(Looper.getMainLooper()).idle()
        !model.hasPendingWork
    }

    private fun viewModel(): NotificationSettingsViewModel {
        val viewModel = NotificationSettingsViewModel(app.activity.application, ActiveRecords())
        settled(viewModel)
        return viewModel
    }

    private fun show(state: NotificationSettingsUi, changes: NotificationSettingsViewModel? = null) {
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    Column {
                        NotificationSettings(
                            state, allowed = true,
                            onTurnOn = {}, onTurnOff = {}, onTime = {}, onDays = {},
                            onWeekday = { day, picked -> changes?.setWeekday(day, picked) }, onAllowedChanged = {},
                        )
                    }
                }
            }
        }
    }

    @Test
    fun turningOffRightAfterTurningOnLeavesItOff() {
        val viewModel = viewModel()

        viewModel.turnOn()
        viewModel.turnOff()
        settled(viewModel)
        // Both changes have finished in order, so this is what the screen shows now
        assertFalse(ReminderPreferences(app.activity).on)
        assertEquals(false, viewModel.state.value?.on)
    }

    @Test
    fun twoDaysTappedBeforeTheFirstIsSavedAreBothKept() {
        val viewModel = viewModel()
        // The screen still shows no picked day when the second one is tapped
        show(NotificationSettingsUi(on = true, days = NotifyDays.Picked), changes = viewModel)

        app.onNodeWithContentDescription("Monday").performClick()
        app.onNodeWithContentDescription("Tuesday").performClick()
        settled(viewModel)

        val stored = runBlocking { ReminderController(app.activity).settings().notifyWeekdays }
        assertEquals(listOf(Weekday.Monday, Weekday.Tuesday), stored)
    }

    @Test
    fun theTimeMenuOpensAtTheChosenTime() {
        val chosen = "18:00"
        show(NotificationSettingsUi(on = true, time = LocalTime(18, 0)))

        app.onNodeWithText(chosen).performClick()

        app.onNode(hasText(chosen) and isSelected()).assertIsDisplayed()
    }

    @Test
    fun reminderAndSyncUseTheChosenClock() {
        val today = java.time.LocalDate.now().atTime(14, 5).atZone(java.time.ZoneId.systemDefault())
        try {
            Look(clock = ClockStyle.TwelveHour).applyFormats()
            app.activityRule.scenario.onActivity {
                it.setContent { StiklingTheme { SyncSection(SyncStatus(lastSuccess = today.toInstant().toEpochMilli())) {} } }
            }
            app.onNodeWithText("2:05 PM", substring = true).assertIsDisplayed()
            show(NotificationSettingsUi(on = true, time = LocalTime(8, 15)))
            app.onNodeWithText("8:15 AM").performClick()
            app.onNode(hasText("8:15 AM") and isSelected()).assertIsDisplayed()
        } finally {
            Look().applyFormats()
        }
    }
}
