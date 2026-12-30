package app.stikling

import android.content.ComponentName
import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import app.stikling.photos.ShareActivity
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

/** A widget tap opens Today and a share opens Add photos, once each, also when the activity is recreated. */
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

    private fun tapWidget() = send(ReminderNotification.EXTRA_OPEN_TODAY)

    private fun send(extra: String) {
        // The scenario only knows the activity while its intent is like the one it was started with
        val open = Intent.makeMainActivity(ComponentName(app, MainActivity::class.java))
            .putExtra(extra, true)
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

    @Test
    fun turningThePhoneAfterAWidgetTapKeepsThePageThatIsOpen() {
        runBlocking { app.records.open().collection() }
        compose.activityRule.scenario.recreate()
        waitFor("Just one plant")
        tapWidget()
        compose.waitForIdle()
        compose.onNodeWithText("Just one plant").performClick()
        waitGone("Plants")

        compose.activityRule.scenario.recreate()

        compose.waitForIdle()
        compose.onNodeWithContentDescription("Back to Today").assertExists()
        compose.onNodeWithText("Plants").assertDoesNotExist()

        // The next tap still closes it
        tapWidget()
        waitFor("Plants")
    }

    @Test
    fun aTapAsksBeforeANoteThatIsNotSavedIsClosed() {
        runBlocking { app.records.open().collection() }
        compose.activityRule.scenario.recreate()
        waitFor("Just one plant")
        compose.onNodeWithText("Just one plant").performClick()
        waitFor("Note")
        compose.onNodeWithText("Note").performScrollTo().performClick()
        waitFor("What did you see?")
        compose.onNodeWithText("What did you see?").performTextInput("New leaf")

        tapWidget()
        waitFor("Leave without saving?")
        compose.onNodeWithText("Keep editing").performClick()
        waitGone("Leave without saving?")
        compose.onNodeWithText("New leaf").assertExists()

        tapWidget()
        waitFor("Leave without saving?")
        compose.onNodeWithText("Leave").performClick()
        waitFor("Plants")
        compose.onNodeWithText("New leaf").assertDoesNotExist()
    }

    @Test
    fun addPhotosStaysClosedWhenThePhoneIsTurnedAfterAShare() {
        runBlocking { app.records.open().collection() }
        compose.activityRule.scenario.recreate()
        waitFor("Plants")
        send(ShareActivity.EXTRA_OPEN_PHOTOS)
        waitFor("Add photos")
        compose.onNodeWithText("Back").performClick()
        waitFor("Plants")

        compose.activityRule.scenario.recreate()

        waitFor("Plants")
        compose.waitForIdle()
        compose.onNodeWithText("Add photos").assertDoesNotExist()
    }
}
