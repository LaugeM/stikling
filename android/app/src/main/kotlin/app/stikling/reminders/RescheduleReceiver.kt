package app.stikling.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.launch

/**
 * Sets the alarm again after a restart, an update of the app, or a change of the clock or time
 * zone, which all lose or move it.
 */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        val result: PendingResult? = goAsync()
        val app = context.applicationContext
        reminderScope.launch {
            try {
                DailyReminderScheduler.rescheduleOrRetry(app)
            } finally {
                result?.finish()
            }
        }
    }

    private companion object {
        val ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
        )
    }
}
