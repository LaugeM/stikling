package app.stikling.reminders

import android.content.Context
import app.stikling.core.model.NotifyDays
import app.stikling.core.model.UserSettings
import app.stikling.core.model.Weekday
import kotlin.time.Clock
import kotlinx.datetime.LocalTime

/**
 * What the Settings screen calls to turn the daily notification on or off and to change its time
 * and days. Each change also sets the alarm again.
 */
internal class ReminderController(context: Context, private val clock: Clock = Clock.System) {
    private val context = context.applicationContext
    private val preferences = ReminderPreferences(this.context)

    val isOn: Boolean get() = preferences.on

    suspend fun settings(): UserSettings = dailyReminders(context).settings()

    /** Turns it on at the saved time, or at 08:00 when no device has picked one. Returns the time. */
    suspend fun turnOn(): LocalTime {
        val time = dailyReminders(context).ensureTime(clock.now())
        preferences.on = true
        reschedule()
        return time
    }

    /** Turns it off. The last handled day stays, so turning it on again the same day doesn't repeat it. */
    suspend fun turnOff() {
        preferences.on = false
        DailyReminderScheduler.cancel(context)
    }

    suspend fun setTime(time: LocalTime) {
        dailyReminders(context).setTime(time, clock.now())
        reschedule()
    }

    suspend fun setDays(days: NotifyDays) {
        dailyReminders(context).setDays(days, clock.now())
        reschedule()
    }

    suspend fun setWeekdays(days: Collection<Weekday>) {
        dailyReminders(context).setWeekdays(days, clock.now())
        reschedule()
    }

    private suspend fun reschedule() = DailyReminderScheduler.reschedule(context, clock)
}
