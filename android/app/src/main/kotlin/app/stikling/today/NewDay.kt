package app.stikling.today

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleStartEffect

/**
 * Calls [tick] for each minute tick and each changed clock or time zone the system sends,
 * while the composition is started. Today uses it to read a day that passes with the app open.
 */
@Composable
internal fun OnTimePassing(key: Any?, checkOnStart: Boolean = false, tick: () -> Unit) {
    val context = LocalContext.current
    val newestTick = rememberUpdatedState(tick)
    LifecycleStartEffect(key) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                newestTick.value()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        // No export flag is needed: Android asks for one only for broadcasts that other apps can send.
        context.registerReceiver(receiver, filter)
        // Catch a day change while the activity was stopped, before the next minute broadcast.
        if (checkOnStart) newestTick.value()
        onStopOrDispose {
            context.unregisterReceiver(receiver)
        }
    }
}
