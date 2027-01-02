package app.stikling.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.stikling.StiklingApplication
import app.stikling.widget.TodayWidgetReceiver
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Reset the daily reminder and the widget after a restart, an update or a clock change. After an
 * update, changes that wait are also given a sync job.
 */
class RescheduleReceiver : BroadcastReceiver() {
    /** The work the last broadcast started, or null when it started none. */
    internal var lastWork: Job? = null
        private set

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        val result: PendingResult? = goAsync()
        val app = context.applicationContext as StiklingApplication
        lastWork = app.appScope.launch {
            try {
                if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) app.sync.appUpdated()
                TodayWidgetReceiver.refresh(app, clear = false)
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
