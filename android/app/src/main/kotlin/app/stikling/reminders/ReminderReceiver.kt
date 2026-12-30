package app.stikling.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import app.stikling.R
import app.stikling.StiklingApplication
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.TimeZone

/** Gets the daily alarm. A broadcast receiver has about ten seconds, so the work stops after nine. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result: PendingResult? = goAsync()
        val app = context.applicationContext as StiklingApplication
        app.appScope.launch {
            try {
                withTimeout(WORK_LIMIT) { handleReminderAlarm(app) }
            } catch (e: TimeoutCancellationException) {
                Log.w(REMINDER_LOG_TAG, "The notification ran out of time")
                DailyReminderScheduler.retryLater(app)
            } finally {
                result?.finish()
            }
        }
    }

    private companion object {
        val WORK_LIMIT = 9.seconds
    }
}

/**
 * What to do when the alarm fires: show the notification if it is due and has something to say,
 * mark the day handled, and set the next alarm. A failure is logged by type only, since a message
 * can quote a record. It leaves the day unhandled and sets a retry, so nothing is lost and the
 * alarm doesn't repeat at once.
 */
internal suspend fun handleReminderAlarm(context: Context, clock: Clock = reminderClock) {
    val app = context.applicationContext as StiklingApplication
    val preferences = ReminderPreferences(app)
    if (!preferences.on) return
    var failed = false
    try {
        val sync = app.sync
        val active = sync.cachedForReminder() ?: return DailyReminderScheduler.retryLater(app, clock)
        val reminders = dailyReminders(app, active)
        noticeNewTime(reminders, preferences, clock.now())
        val due = reminders.due(
            clock.now(),
            TimeZone.currentSystemDefault(),
            preferences.handledOn,
            app.displayContext(null).getString(R.string.today_language),
        )
        if (due != null) sync.ifCurrent(active) {
            val text = due.text
            if (text != null && NotificationManagerCompat.from(app).areNotificationsEnabled()) {
                ReminderNotification.show(app, text, language = due.language)
            }
            preferences.handledOn = due.day
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        failed = true
        Log.w(REMINDER_LOG_TAG, "The notification failed: ${e.javaClass.name}")
    }
    DailyReminderScheduler.rescheduleOrRetry(app, clock, notBefore = if (failed) clock.now() + RETRY_AFTER else null)
}
