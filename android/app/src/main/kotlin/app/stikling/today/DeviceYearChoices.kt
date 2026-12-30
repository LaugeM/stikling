package app.stikling.today

import android.content.Context
import app.stikling.core.storage.RecordSpace
import app.stikling.core.today.LocalYearChoices
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The single pending season is private to this person, not their currently selected collection.
 * Commit before updating the screen: stopping the process immediately after Hide must not bring it back. */
internal class DeviceYearChoices(context: Context) : LocalYearChoices {
    private val prefs = context.applicationContext.getSharedPreferences("today-year-choices", Context.MODE_PRIVATE)
    private val changed = MutableStateFlow(0L)
    val revision = changed.asStateFlow()

    override fun read(person: RecordSpace) = prefs.getInt(person.id, -1).takeIf { it != -1 }

    @Synchronized override fun keep(person: RecordSpace, year: Int) {
        if (read(person) == year) return
        check(prefs.edit().putInt(person.id, year).commit())
        changed.update { it + 1 }
    }

    /** A slow publication of a previous season cannot clear a newer choice. Removal forgets all seasons for this person. */
    @Synchronized fun forget(person: RecordSpace, year: Int? = null) {
        val existing = read(person) ?: return
        if (year != null && existing != year) return
        check(prefs.edit().remove(person.id).commit())
        changed.update { it + 1 }
    }
}
