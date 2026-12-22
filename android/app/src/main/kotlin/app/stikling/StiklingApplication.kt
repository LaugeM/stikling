package app.stikling

import android.app.Application
import android.content.res.Configuration
import androidx.core.content.edit
import app.stikling.account.Accounts
import app.stikling.reminders.DailyReminderScheduler
import app.stikling.reminders.ReminderNotification
import app.stikling.reminders.ReminderPreferences
import app.stikling.reminders.reminderScope
import app.stikling.storage.AndroidRecordStorage
import app.stikling.widget.TodayWidgetReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Owns what lives as long as the process: the record store, opened when first asked for. */
open class StiklingApplication : Application() {
    internal open val account by lazy { Accounts.session(this) }
    internal val records by lazy { AndroidRecordStorage(this, recover = media::recoverRestores) }
    internal val media by lazy { app.stikling.storage.FileMediaStore(filesDir.toPath().resolve("media"), Dispatchers.IO) }
    internal val collectionView = kotlinx.coroutines.flow.MutableStateFlow(CollectionView())
    internal val photos by lazy {
        app.stikling.photos.Photos(
            reminderScope, app.stikling.photos.PhotoInbox(this), records::open, { media },
            active = { sync.state.value.active }, saved = { sync.localWrite(it) },
        )
    }
    internal val backupDays by lazy { BackupDays(this) }
    internal val sync by lazy {
        val times = getSharedPreferences("sync", MODE_PRIVATE)
        val choices = getSharedPreferences("open-collection", MODE_PRIVATE)
        AppSync(
            reminderScope, account, records::open, { media }, { Accounts.api(account, it) }, collectionView,
            readLast = { times.getLong(it, 0).takeIf { time -> time > 0 } },
            saveLast = { person, time -> times.edit { putLong(person, time) } },
            readChoice = { choices.getString(it, null) },
            saveChoice = { person, id -> choices.edit { putString(person, id) } },
            clearNotification = { ReminderNotification.clear(this) },
            reschedule = { if (ReminderPreferences(this).on) DailyReminderScheduler.rescheduleOrRetry(this) },
            jobs = SyncWork(this),
            refreshWidgets = { clear -> TodayWidgetReceiver.refresh(this, clear) },
        )
    }

    private var fontScale = 0f

    override fun onCreate() {
        super.onCreate()
        fontScale = resources.configuration.fontScale
        ReminderNotification.createChannel(this)
        sync
        val started = System.currentTimeMillis()
        reminderScope.launch(Dispatchers.IO) { clearOldBackupWork(cacheDir, started) }
    }

    // The widget is laid out for one text size. No broadcast tells a stopped app about a new one.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.fontScale == fontScale) return
        fontScale = newConfig.fontScale
        TodayWidgetReceiver.refresh(this, clear = false)
    }
}
