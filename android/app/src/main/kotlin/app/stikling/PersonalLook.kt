package app.stikling

import android.app.UiModeManager
import android.content.Context
import android.os.Build
import androidx.core.content.edit
import app.stikling.core.settings.*
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordSpace
import app.stikling.reminders.ReminderNotification
import app.stikling.settings.PersonalSettingsUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class Look(
    val theme: ThemeMode = ThemeMode.System,
    val textSize: TextSize = TextSize.Normal,
    val highContrast: Boolean = false,
    val reduceMotion: Boolean = false,
    val largeButtons: Boolean = false,
    val language: String? = null,
    val everydayNames: EverydayNameLanguage? = null,
    val dates: DateStyle = DateStyle.DayFirst,
    val clock: ClockStyle = ClockStyle.TwentyFourHour,
    val recentChangesDays: Int = 14,
)

/**
 * The display choices of whoever used the app last, kept where they can be read before anything is drawn. The
 * person's settings record is what counts, and this is only a copy of it. [StiklingActivity] shows it.
 */
internal class PersonalLook(private val context: Context) {
    private val preferences = context.getSharedPreferences("personal_look", Context.MODE_PRIVATE)
    private val look = MutableStateFlow(
        Look(
            ThemeMode.entries.find { it.name == preferences.getString(THEME, null) } ?: ThemeMode.System,
            TextSize.entries.find { it.name == preferences.getString(TEXT_SIZE, null) } ?: TextSize.Normal,
            preferences.getBoolean("highContrast", false),
            preferences.getBoolean("reduceMotion", false),
            preferences.getBoolean("largeButtons", false),
            preferences.getString("language", null),
            EverydayNameLanguage.entries.find { it.name == preferences.getString("everydayNames", null) },
            DateStyle.entries.find { it.name == preferences.getString("dates", null) } ?: DateStyle.DayFirst,
            ClockStyle.entries.find { it.name == preferences.getString("clock", null) } ?: ClockStyle.TwentyFourHour,
            preferences.getInt("recentChangesDays", 14),
        ),
    )
    val state: StateFlow<Look> = look.asStateFlow()

    /** Called when the records in use or their settings change. [ui] is null until this person's settings can be read. */
    fun follow(active: ActiveRecords, ui: PersonalSettingsUi?) {
        val page = ui?.page
        when {
            page != null -> keep(active.person, with(page) {
                Look(theme, textSize, highContrast, reduceMotion, largeButtons, language, everydayNames,
                    dates, clock, recentChangesDays)
            })
            // Still being read, which is over in a moment
            ui != null && !ui.unreadable -> Unit
            // What was chosen before signing in moves along to the account, so it stays until the account's is known
            else -> if (owner() !in setOf(null, active.person.id, MainSpaces.person.id)) keep(active.person, Look())
        }
    }

    /** The person's data is being removed from the phone. */
    fun forget(space: RecordSpace) {
        if (owner() == space.id) keep(null, Look())
    }

    private fun owner() = preferences.getString(OWNER, null)

    @Synchronized
    private fun keep(person: RecordSpace?, next: Look) {
        if (owner() == person?.id && look.value == next) return
        preferences.edit(commit = person == null) {
            putString(OWNER, person?.id)
            putString(THEME, next.theme.name)
            putString(TEXT_SIZE, next.textSize.name)
            putBoolean("highContrast", next.highContrast)
            putBoolean("reduceMotion", next.reduceMotion)
            putBoolean("largeButtons", next.largeButtons)
            putString("language", next.language)
            putString("everydayNames", next.everydayNames?.name)
            putString("dates", next.dates.name)
            putString("clock", next.clock.name)
            putInt("recentChangesDays", next.recentChangesDays)
        }
        if (next.theme != look.value.theme) tellAndroid(next.theme)
        if (next.language != look.value.language) (context.applicationContext as? StiklingApplication)?.let { app ->
            app.useLanguage(next.language)
            // The system can show this channel before the next notification is posted.
            ReminderNotification.createChannel(app)
        }
        val previous = look.value
        next.applyFormats()
        look.value = next
        if (previous.language != next.language || previous.dates != next.dates || previous.clock != next.clock) {
            app.stikling.widget.TodayWidgetReceiver.refresh(context, clear = false)
        }
    }

    /** Android draws the window it shows while the app starts, before any of our code runs, and remembers this for it. */
    private fun tellAndroid(theme: ThemeMode) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        context.getSystemService(UiModeManager::class.java).setApplicationNightMode(
            when (theme) {
                ThemeMode.System -> UiModeManager.MODE_NIGHT_AUTO
                ThemeMode.Light -> UiModeManager.MODE_NIGHT_NO
                ThemeMode.Dark -> UiModeManager.MODE_NIGHT_YES
            },
        )
    }

    private companion object {
        const val OWNER = "owner"
        const val THEME = "theme"
        const val TEXT_SIZE = "text_size"
    }
}
