package app.stikling.today

import android.content.Intent
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A changed clock calls the tick while the composable is started, and not once it is gone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NewDayTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun aTimeChangeCallsTickOnlyWhileShown() {
        val ticks = AtomicInteger()
        val shown = mutableStateOf(true)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                if (shown.value) OnTimePassing("test") { ticks.incrementAndGet() }
            }
        }
        ui.waitForIdle()

        RuntimeEnvironment.getApplication().sendBroadcast(Intent(Intent.ACTION_TIME_CHANGED))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, ticks.get())

        // Gone from the composition, so the receiver is unregistered and nothing calls the tick
        ui.activityRule.scenario.onActivity { shown.value = false }
        ui.waitForIdle()
        RuntimeEnvironment.getApplication().sendBroadcast(Intent(Intent.ACTION_TIME_CHANGED))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, ticks.get())
    }
}
