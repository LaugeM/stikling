package app.stikling

import android.app.UiModeManager
import android.content.Context
import android.os.Build
import androidx.core.content.edit
import app.stikling.core.settings.TextSize
import app.stikling.core.settings.ThemeMode
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordSpace
import app.stikling.settings.PersonalSettingsUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class Look(val theme: ThemeMode = ThemeMode.System, val textSize: TextSize = TextSize.Normal)

/**
 * The theme and text size of whoever used the app last, kept where they can be read before anything is drawn. The
 * person's settings record is what counts, and this is only a copy of it. [StiklingActivity] shows it.
 */
internal class PersonalLook(private val context: Context) {
    private val preferences = context.getSharedPreferences("personal_look", Context.MODE_PRIVATE)
    private val look = MutableStateFlow(
        Look(
            ThemeMode.entries.find { it.name == preferences.getString(THEME, null) } ?: ThemeMode.System,
            TextSize.entries.find { it.name == preferences.getString(TEXT_SIZE, null) } ?: TextSize.Normal,
        ),
    )
    val state: StateFlow<Look> = look.asStateFlow()

    /** Called when the records in use or their settings change. [ui] is null until this person's settings can be read. */
    fun follow(active: ActiveRecords, ui: PersonalSettingsUi?) {
        val page = ui?.page
        when {
            page != null -> keep(active.person, Look(page.theme, page.textSize))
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
        }
        if (next.theme != look.value.theme) tellAndroid(next.theme)
        look.value = next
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
