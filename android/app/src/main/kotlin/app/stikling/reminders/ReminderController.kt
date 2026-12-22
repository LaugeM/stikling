package app.stikling.reminders

import android.content.Context
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.model.NotifyDays
import app.stikling.core.model.UserSettings
import app.stikling.core.model.Weekday
import kotlin.time.Clock
import kotlinx.datetime.LocalTime

/**
 * What the Settings screen calls to turn the daily notification on or off and to change its time
 * and days. Each change also sets the alarm again.
 */
internal class ReminderController(
    context: Context,
    private val clock: Clock = Clock.System,
    private val active: ActiveRecords = ActiveRecords(),
) {
    private val context = context.applicationContext as StiklingApplication
    private val preferences = ReminderPreferences(this.context)

    val isOn: Boolean get() = preferences.on

    suspend fun settings(): UserSettings = dailyReminders(context, active).settings()

    /** Turns it on at the saved time, or at 08:00 when no device has picked one. Returns the time. */
    suspend fun turnOn(): LocalTime {
        val time = dailyReminders(context, active).ensureTime()
        // The day before is over, also when it was never handled because the notification was off
        preferences.skipThrough(yesterday(clock.now()))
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
        dailyReminders(context, active).setTime(time, clock.now())
        reschedule()
    }

    suspend fun setDays(days: NotifyDays) {
        dailyReminders(context, active).setDays(days, clock.now())
        reschedule()
    }

    suspend fun setWeekdays(days: Collection<Weekday>) {
        dailyReminders(context, active).setWeekdays(days, clock.now())
        reschedule()
    }

    private suspend fun reschedule() {
        context.sync.localWrite(active)
        DailyReminderScheduler.reschedule(context, clock)
    }
}
