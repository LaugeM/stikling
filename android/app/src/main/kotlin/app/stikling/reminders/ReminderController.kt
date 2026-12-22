package app.stikling.reminders

import android.content.Context
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.model.NotifyDays
import app.stikling.core.model.UserSettings
import app.stikling.core.model.Weekday
import kotlin.time.Clock
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime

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
        skipEarlierDays()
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
        skipEarlierDays()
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

    /**
     * Days before today are over when the person turns it on or picks a new time. Without this, a
     * late evening time picked just after midnight would show the notification for yesterday at once.
     */
    private fun skipEarlierDays() {
        val yesterday = clock.now().toLocalDateTime(TimeZone.currentSystemDefault()).date.minus(DatePeriod(days = 1))
        val handled = preferences.handledOn
        if (handled == null || handled < yesterday) preferences.handledOn = yesterday
    }

    private suspend fun reschedule() {
        context.sync.localWrite(active)
        DailyReminderScheduler.reschedule(context, clock)
    }
}
