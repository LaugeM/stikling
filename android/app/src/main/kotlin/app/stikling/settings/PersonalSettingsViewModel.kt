package app.stikling.settings

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.settings.SettingsWrites
import app.stikling.core.today.RecordWrite
import app.stikling.reminders.DailyReminderScheduler
import app.stikling.reminders.ReminderPreferences
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate

/**
 * Made for one person, once their settings have been read from the server. It stays when another collection is opened,
 * so what is being saved is neither dropped nor left without its message.
 */
internal class PersonalSettingsViewModel(application: Application, active: ActiveRecords) : AndroidViewModel(application) {
    private val app = application as StiklingApplication
    private val session = PersonalSettingsSession(
        active, app.records::open, recheck = { app.sync.recheckSettings(active) },
        isCurrent = { app.sync.isSignedIn(active) },
        saved = { setting ->
            // The open collection is the one that has to show it
            app.sync.localWrite(app.sync.state.value.active?.takeIf { it.login === active.login } ?: active)
            // The notification can be set to come on the round days
            if (setting == PersonalSetting.RoundDays && ReminderPreferences(app).on) DailyReminderScheduler.rescheduleOrRetry(app)
        },
        // Only the type: a message can quote a record.
        failed = { Log.e("PersonalSettings", "The settings could not be read or saved: ${it.javaClass.name}") },
    )
    val state: StateFlow<PersonalSettingsUi> = session.state

    init {
        refresh(active)
    }

    /** Reads the settings again, e.g. after a sync. */
    fun refresh(active: ActiveRecords) {
        viewModelScope.launch { session.load(active) }
    }

    // What was picked right before the app is closed is still saved
    fun choose(setting: PersonalSetting, typed: String? = null, change: SettingsWrites.(LocalDate) -> RecordWrite) {
        viewModelScope.launch { withContext(NonCancellable) { session.choose(setting, typed, change) } }
    }

    fun forget(setting: PersonalSetting) = session.forget(setting)
}
