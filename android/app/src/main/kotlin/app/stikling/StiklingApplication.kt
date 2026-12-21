package app.stikling

import android.app.Application
import androidx.core.content.edit
import app.stikling.account.Accounts
import app.stikling.reminders.DailyReminderScheduler
import app.stikling.reminders.ReminderNotification
import app.stikling.reminders.ReminderPreferences
import app.stikling.reminders.reminderScope
import app.stikling.storage.AndroidRecordStorage
import app.stikling.widget.TodayWidgetReceiver

/** Owns what lives as long as the process: the record store, opened when first asked for. */
open class StiklingApplication : Application() {
    internal open val account by lazy { Accounts.session(this) }
    internal val records by lazy { AndroidRecordStorage(this) }
    internal val media by lazy { app.stikling.storage.FileMediaStore(filesDir.toPath().resolve("media"), kotlinx.coroutines.Dispatchers.IO) }
    internal val collectionView = kotlinx.coroutines.flow.MutableStateFlow(CollectionView())
    internal val sync by lazy {
        val times = getSharedPreferences("sync", MODE_PRIVATE)
        AppSync(
            reminderScope, account, records::open, { media }, { Accounts.api(account, it) }, collectionView,
            readLast = { times.getLong(it, 0).takeIf { time -> time > 0 } },
            saveLast = { person, time -> times.edit { putLong(person, time) } },
            clearNotification = { ReminderNotification.clear(this) },
            reschedule = { if (ReminderPreferences(this).on) DailyReminderScheduler.rescheduleOrRetry(this) },
            refreshWidgets = { TodayWidgetReceiver.refresh(this) },
        )
    }

    override fun onCreate() {
        super.onCreate()
        ReminderNotification.createChannel(this)
        sync
    }
}
