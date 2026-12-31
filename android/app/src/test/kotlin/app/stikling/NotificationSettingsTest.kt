package app.stikling

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.webField
import app.stikling.reminders.ReminderNotification
import app.stikling.reminders.ReminderPreferences
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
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
    @Config(qualifiers = "en-rUS-w393dp-h852dp")
    fun theReminderFollowsClockChoicesInAmericanEnglish() = checkReminderClock("More", "Settings")

    @Test
    @Config(qualifiers = "da-rDK-w393dp-h852dp")
    fun theReminderFollowsClockChoicesInDanish() = checkReminderClock("Mere", "Indstillinger")

    private fun checkReminderClock(more: String, settings: String) {
        val records = (app.activity.application as StiklingApplication).records
        val twelve = app.activity.getString(R.string.display_clock12)
        val twentyFour = app.activity.getString(R.string.display_clock24)
        fun tap(text: String) {
            app.waitUntilExactlyOneExists(hasText(text), 10_000)
            app.onNodeWithText(text).performScrollTo().performClick()
        }
        fun option(text: String) = app.onNode(hasText(text) and hasAnyAncestor(isPopup()))
        fun pick(current: String, next: String) {
            tap(current)
            option(current).assertIsSelected()
            option(next).performScrollTo().performClick()
            app.waitUntilDoesNotExist(isPopup(), 10_000)
        }
        fun checkTime(label: String, stored: String) {
            app.waitUntilExactlyOneExists(hasText(label), 10_000)
            app.onNodeWithText(label).performScrollTo().assertIsDisplayed()
            assertEquals(JsonPrimitive(stored), runBlocking {
                records.open().list(MainSpaces.person, "settings").single().data.webField("notifyAt")
            })
        }

        app.openSettings(more, settings)
        tap(app.activity.getString(R.string.notify_daily))
        pick("08:00", "00:00")
        checkTime("00:00", "00:00:00")
        tap(twelve)
        checkTime("12:00 AM", "00:00:00")
        pick("12:00 AM", "12:00 PM")
        checkTime("12:00 PM", "12:00:00")
        tap(twentyFour)
        checkTime("12:00", "12:00:00")

        pick("12:00", "13:15")
        checkTime("13:15", "13:15:00")
        tap(twelve)
        checkTime("1:15 PM", "13:15:00")
        tap("1:15 PM")
        option("1:15 PM").assertIsSelected()
        // The minute formatter is not a new five-minute choice in the quarter-hour menu.
        option("1:05 PM").assertDoesNotExist()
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
