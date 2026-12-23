package app.stikling

import android.content.ComponentName
import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import app.stikling.problems.ProblemRecords.collection
import app.stikling.reminders.ReminderNotification
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A widget tap opens Today, also after Android has ended the process. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MainActivityOpenTodayTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val app = RuntimeEnvironment.getApplication() as StiklingApplication

    @After
    fun closeTheStore() = runBlocking { app.records.close() }

    private fun waitFor(text: String) {
        compose.waitUntil(20_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitGone(text: String) {
        compose.waitUntil(20_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }
    }

    private fun tapWidget() {
        // The scenario only knows the activity while its intent is like the one it was started with
        val open = Intent.makeMainActivity(ComponentName(app, MainActivity::class.java))
            .putExtra(ReminderNotification.EXTRA_OPEN_TODAY, true)
        compose.activityRule.scenario.onActivity {
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, open)
        }
    }

    @Test
    fun aWidgetTapAfterTheProcessEndedStillOpensToday() {
        runBlocking { app.records.open().collection() }
        compose.activityRule.scenario.recreate()
        waitFor("Plants")

        // The first tap counts, and a plant's page opened from Today covers the tabs
        tapWidget()
        compose.onNodeWithText("Plants").performClick()
        waitFor("Fern")
        compose.onNodeWithText("Fern").performClick()
        waitFor("About this plant")

        // Android ends the process and the widget is tapped again
        compose.activityRule.scenario.recreate()
        tapWidget()

        // Today is shown, not the plant's page
        waitGone("About this plant")
        waitFor("Today")
    }
}
