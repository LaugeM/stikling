package app.stikling

import android.app.Application
import app.stikling.reminders.DailyReminderScheduler
import app.stikling.reminders.ReminderNotification
import app.stikling.reminders.ReminderPreferences
import app.stikling.reminders.reminderScope
import app.stikling.storage.AndroidRecordStorage
import kotlinx.coroutines.launch

/** Owns what lives as long as the process: the record store, opened when first asked for. */
class StiklingApplication : Application() {
    internal val records by lazy { AndroidRecordStorage(this) }

    override fun onCreate() {
        super.onCreate()
        ReminderNotification.createChannel(this)
        // The time or days may have been changed by a sync or on another screen since the alarm was set
        reminderScope.launch {
            if (ReminderPreferences(this@StiklingApplication).on) {
                DailyReminderScheduler.rescheduleOrRetry(this@StiklingApplication)
            }
        }
    }
}
