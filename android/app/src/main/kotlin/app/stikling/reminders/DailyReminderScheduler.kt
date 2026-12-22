package app.stikling.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.reminders.DailyReminder
import app.stikling.core.reminders.DailyReminders
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime

/** The clock the notification reads. Tests set it. */
internal var reminderClock: Clock = Clock.System

/** Where the receivers and the app start do their work, so a receiver can return before it ends. */
internal val reminderScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

internal const val REMINDER_LOG_TAG = "DailyReminder"

/** How long to wait before trying again after a failure. */
internal val RETRY_AFTER = 15.minutes

/** The daily notification's rules and settings for this device's records. */
internal suspend fun dailyReminders(context: Context, active: ActiveRecords): DailyReminders {
    val app = context.applicationContext as StiklingApplication
    return app.sync.reminders(active)
}

/** The local day before the one [now] is on. */
internal fun yesterday(now: Instant): LocalDate =
    now.toLocalDateTime(TimeZone.currentSystemDefault()).date.minus(DatePeriod(days = 1))

/**
 * A new time counts from when it was picked, here or on another device. Without this, a late
 * evening time picked just after midnight would show the notification for the day before at once.
 */
internal suspend fun noticeNewTime(reminders: DailyReminders, preferences: ReminderPreferences, now: Instant) {
    val time = DailyReminder.time(reminders.settings())
    val seen = preferences.seenTime
    if (seen == time) return
    val changedAt = reminders.settingsChangedAt()
    val yesterday = yesterday(now)
    if (seen != null && changedAt != null && changedAt > DailyReminder.at(yesterday, time, TimeZone.currentSystemDefault())) {
        preferences.skipThrough(yesterday)
    }
    preferences.seenTime = time
}

/**
 * Keeps one alarm set for the next time the notification is due, while it is on. The alarm is
 * inexact but fires in Doze, which needs no exact alarm permission.
 */
internal object DailyReminderScheduler {
    private const val REQUEST_CODE = 1
    private val CLOSE = 20.minutes
    private val MARGIN = 15.minutes
    private val LONGEST_WINDOW = 60.minutes

    /**
     * Sets the alarm for the next time from the settings and the last handled day. A time that
     * has just gone by and is still due is set for now. [notBefore] holds it back, for a retry.
     */
    suspend fun reschedule(context: Context, clock: Clock = reminderClock, notBefore: Instant? = null) {
        val app = context.applicationContext
        val preferences = ReminderPreferences(app)
        if (!preferences.on) {
            cancel(app)
            return
        }
        val now = clock.now()
        val sync = (app as StiklingApplication).sync
        val active = sync.cachedForReminder() ?: return retryLater(app, clock)
        val reminders = dailyReminders(app, active)
        noticeNewTime(reminders, preferences, now)
        val next = reminders.nextAt(now, TimeZone.currentSystemDefault(), preferences.handledOn)
        // Read again: it may have been turned off while the settings were read
        if (!preferences.on) return cancel(app)
        val at = listOfNotNull(next, now, notBefore).max()
        sync.ifCurrent(active) { scheduleAt(app, wakeAt(now, at)) }
    }

    /**
     * When to wake for a notification due at [at]. Android may deliver an inexact alarm late by
     * three quarters of the time until it, up to an hour, so an alarm set hours ahead could come
     * an hour late. A time further off than [CLOSE] gets an earlier wake instead, placed so that
     * even at the end of its window there is still [CLOSE] minus [MARGIN] left. That wake finds
     * nothing due and sets the next one, and the last alarm is set at most [CLOSE] ahead, so it
     * comes within 15 minutes, as the web's notification job does.
     */
    internal fun wakeAt(now: Instant, at: Instant): Instant {
        val left = at - now
        if (left <= CLOSE) return at
        val room = left - MARGIN
        // A wake s ahead can come as late as s + min(0.75 s, 1 hour), which must stay within room
        val step = if (room >= LONGEST_WINDOW * 7 / 3) room - LONGEST_WINDOW else room * 4 / 7
        return now + step
    }

    /** Reschedules, and when that fails sets a retry instead, so a failure never ends the daily alarm. */
    suspend fun rescheduleOrRetry(context: Context, clock: Clock = reminderClock, notBefore: Instant? = null) {
        try {
            reschedule(context, clock, notBefore)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(REMINDER_LOG_TAG, "Could not set the alarm: ${e.javaClass.name}")
            retryLater(context, clock)
        }
    }

    /** For when the work could not finish: an alarm in a few minutes, if the notification is on. */
    fun retryLater(context: Context, clock: Clock = reminderClock) {
        val app = context.applicationContext
        if (ReminderPreferences(app).on) scheduleAt(app, clock.now() + RETRY_AFTER)
    }

    fun cancel(context: Context) {
        val app = context.applicationContext
        val alarms = app.getSystemService(AlarmManager::class.java)
        val pending = pendingIntent(app)
        alarms.cancel(pending)
        pending.cancel()
    }

    private fun scheduleAt(context: Context, at: Instant) {
        context.getSystemService(AlarmManager::class.java)
            .setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilliseconds(), pendingIntent(context))
    }

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, ReminderReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
