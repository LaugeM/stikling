package app.stikling

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import app.stikling.photos.ShareActivity
import app.stikling.reminders.ReminderNotification
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * An app started by an install screen or a tool is started again by a tap on its icon, on top of what is open.
 * The second one closes at once, so the first one comes back as it was.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityLauncherTest {
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val main = ComponentName(app, MainActivity::class.java)

    @After
    fun closeTheStore() = runBlocking { app.records.close() }

    private fun icon() = Intent.makeMainActivity(main).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun closesAtOnce(intent: Intent, onTop: Boolean = true, saved: Bundle? = null): Boolean {
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent)
        shadowOf(controller.get()).setIsTaskRoot(!onTop)
        controller.create(saved)
        return controller.get().isFinishing.also { controller.destroy() }
    }

    @Test
    fun aTapOnTheIconNeverOpensASecondOneOnTopOfTheFirst() {
        assertEquals(true, closesAtOnce(icon()))
    }

    @Test
    fun theFirstOneStaysOpen() {
        assertEquals(false, closesAtOnce(icon(), onTop = false))
    }

    @Test
    fun aNotificationAWidgetAndAShareStillOpenOnTop() {
        for (extra in listOf(ReminderNotification.EXTRA_OPEN_TODAY, ShareActivity.EXTRA_OPEN_PHOTOS)) {
            val open = Intent().setComponent(main).putExtra(extra, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            assertEquals(extra, false, closesAtOnce(open))
        }
    }

    /** Without a task of its own the app would lie on top of the app that started it, and nothing would open. */
    @Test
    fun oneStartedInsideAnotherAppsTaskStaysOpen() {
        assertEquals(false, closesAtOnce(Intent.makeMainActivity(main)))
    }

    @Test
    fun oneThatIsMadeAgainStaysOpen() {
        assertEquals(false, closesAtOnce(icon(), saved = Bundle()))
    }
}
