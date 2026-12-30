package app.stikling

import app.stikling.reminders.ReminderNotification
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.reminders.ReminderPreferences
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "en-rGB-w393dp-h852dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class NotificationSettingsTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test
    fun aFailedFirstEditExplainsWhyTheSwitchStayedOff() {
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    Column {
                        NotificationSettings(
                            NotificationSettingsUi(needsSync = true), allowed = true,
                            onTurnOn = {}, onTurnOff = {}, onTime = {}, onDays = {},
                            onWeekday = { _, _ -> }, onAllowedChanged = {},
                        )
                    }
                }
            }
        }
        app.onNodeWithText("Daily notification").assertIsOff()
        app.onNodeWithText(app.activity.getString(R.string.notify_needs_sync)).assertExists()
    }

    @Test
    fun turningOnShowsTheTimeAndDays() {
        app.openSettings()
        app.waitUntilExactlyOneExists(hasText("Daily notification"), 5_000)
        val setting = app.onNodeWithText("Daily notification")
        setting.performScrollTo().assertIsOff().performClick()
        app.waitUntilExactlyOneExists(hasText("Every day"), 5_000)
        setting.assertIsOn()
        val manager = checkNotNull(app.activity.getSystemService(android.app.NotificationManager::class.java))
        ReminderNotification.show(app.activity, "Due today")
        app.onNodeWithText("Send a test notification").performScrollTo().performClick()
        val texts = manager.activeNotifications.map { it.notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT) }
        assertTrue("Due today" in texts)
        assertTrue(app.activity.getString(R.string.notify_sample) in texts)
        assertTrue(ReminderPreferences(app.activity).on)
        app.onNodeWithText("Pick days").performScrollTo().performClick()
        app.waitUntilExactlyOneExists(hasText("With no day picked, nothing is sent."), 5_000)
        // Round days isn't offered before there are round days, so only the setting itself is there
        app.onAllNodesWithText("Round days").assertCountEquals(1)
        setting.performScrollTo().performClick()
        app.waitUntilDoesNotExist(hasText("Pick days"), 5_000)
        setting.assertIsOff()
    }
}
