package app.stikling.reminders

import android.content.Context
import androidx.core.content.edit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime

/**
 * The daily notification's state on this device, which is not synced: whether it is on, and the
 * last day it was handled (shown, or skipped because there was nothing to say). The time and the
 * days belong to the synced settings record instead.
 */
internal class ReminderPreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("daily_reminder", Context.MODE_PRIVATE)

    var on: Boolean
        get() = preferences.getBoolean(ON, false)
        // commit, not apply: a receiver can end right after it writes, and the alarm must not repeat a day
        set(value) = preferences.edit(commit = true) { putBoolean(ON, value) }

    var handledOn: LocalDate?
        get() = preferences.getString(HANDLED_ON, null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        set(value) = preferences.edit(commit = true) {
            if (value == null) remove(HANDLED_ON) else putString(HANDLED_ON, value.toString())
        }

    /** The time last read from the settings, to notice when it changes here or on another device. */
    var seenTime: LocalTime?
        get() = preferences.getString(SEEN_TIME, null)?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
        set(value) = preferences.edit(commit = true) {
            if (value == null) remove(SEEN_TIME) else putString(SEEN_TIME, value.toString())
        }

    /** Counts every day up to and including [day] as handled. */
    fun skipThrough(day: LocalDate) {
        val handled = handledOn
        if (handled == null || handled < day) handledOn = day
    }

    private companion object {
        const val ON = "on"
        const val HANDLED_ON = "handled_on"
        const val SEEN_TIME = "seen_time"
    }
}
