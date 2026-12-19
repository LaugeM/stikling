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
    internal val media by lazy { app.stikling.storage.FileMediaStore(filesDir.toPath().resolve("media"), kotlinx.coroutines.Dispatchers.IO) }
    internal val collectionView = kotlinx.coroutines.flow.MutableStateFlow(CollectionView())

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
