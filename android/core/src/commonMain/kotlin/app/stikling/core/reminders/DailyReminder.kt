package app.stikling.core.reminders

import app.stikling.core.care.plusDays
import app.stikling.core.model.NotifyDays
import app.stikling.core.model.RecordReader
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.model.UserSettings
import app.stikling.core.model.Weekday
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.latestSettings
import app.stikling.core.sync.settingsReady
import app.stikling.core.sync.string
import app.stikling.core.today.TodayLoader
import app.stikling.core.today.TodayNotice
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.offsetAt
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The rules of the daily notification, the same as the web's: `NotificationRules` on the server
 * for when, and `NoticeUpload` for which days and how long a text may be. The phone works the text
 * out itself at the time, from what is stored, so it needs no account or network.
 */
object DailyReminder {
    val DEFAULT_TIME = LocalTime(8, 0)

    /** A day more than this late after its time is skipped, e.g. because the phone was off. */
    val MISSED_AFTER = 2.hours

    /** The longest text the server takes for a day. The phone cuts to the same length. */
    const val MAX_TEXT_LENGTH = 400

    /** The time from the settings, on a quarter hour. 08:00 when none is set or it can't be read. */
    fun time(settings: UserSettings): LocalTime = parse(settings.notifyAt) ?: DEFAULT_TIME

    /** Reads the stored time ("08:00:00", or "08:00"), kept on a quarter hour as the web does. */
    fun parse(text: String?): LocalTime? {
        val time = text?.let { runCatching { LocalTime.parse(it.trim()) }.getOrNull() } ?: return null
        return quarter(time)
    }

    fun quarter(time: LocalTime) = LocalTime(time.hour, time.minute / 15 * 15)

    /** The time as the web's TimeOnly is written in JSON. */
    fun stored(time: LocalTime): String {
        val quarter = quarter(time)
        return "${two(quarter.hour)}:${two(quarter.minute)}:00"
    }

    private fun two(value: Int) = value.toString().padStart(2, '0')

    /** Whether the person wants a notification on this day: every day, their round days or the picked weekdays. */
    fun wanted(day: LocalDate, settings: UserSettings): Boolean {
        val weekday = Weekday.entries[day.dayOfWeek.ordinal]
        return when (settings.notifyOn) {
            NotifyDays.EveryDay -> true
            NotifyDays.RoundDays -> weekday in settings.roundDays.orEmpty()
            NotifyDays.Picked -> weekday in settings.notifyWeekdays.orEmpty()
        }
    }

    /**
     * A local time as a moment. A time that doesn't exist because the clocks jump forward is one hour
     * later on the clock, as in NotificationRules.At. A time that comes twice when they go back is the
     * second one, as .NET's TimeZoneInfo takes it on the server.
     */
    fun at(day: LocalDate, time: LocalTime, zone: TimeZone): Instant {
        val local = LocalDateTime(day, time)
        val first = local.toInstant(zone)
        if (first.toLocalDateTime(zone) != local) {
            // Advance the clock face, not the instant. A half-hour gap still gets a full hour.
            val shifted = (local.toInstant(TimeZone.UTC) + 1.hours).toLocalDateTime(TimeZone.UTC)
            val candidate = shifted.toInstant(zone)
            // If even the shifted time does not exist, keep the platform's gap resolution.
            return if (candidate.toLocalDateTime(zone) == shifted) candidate else first
        }
        // Looking only an hour ahead misses the start of a two-hour overlap.
        val later = local.toInstant(zone.offsetAt(first + 24.hours))
        return if (later > first && later.toLocalDateTime(zone) == local) later else first
    }

    /**
     * The day whose notification is due now: from its time until [MISSED_AFTER] later, unless it was
     * already handled (shown, or skipped because there was nothing to say). That is today, or
     * yesterday when its time was so late that the alarm came after midnight.
     */
    fun dueDay(now: Instant, zone: TimeZone, time: LocalTime, handledOn: LocalDate?): LocalDate? {
        val today = now.toLocalDateTime(zone).date
        val handled = believed(handledOn, today)
        return days(today, handled).firstOrNull { day ->
            val at = at(day, time, zone)
            (handled == null || day > handled) && now >= at && now < at + MISSED_AFTER
        }
    }

    /**
     * A day handled more than one day ahead of today was noted while the phone's clock was ahead, and is forgotten,
     * or nothing would be sent until that day came. One day ahead can be right after travelling west.
     */
    private fun believed(handledOn: LocalDate?, today: LocalDate) = handledOn?.takeIf { it <= today.plusDays(1) }

    /**
     * Yesterday counts only when an earlier day was handled, so turning the notification on for the
     * first time just after midnight doesn't show one for the day before.
     */
    private fun days(today: LocalDate, handledOn: LocalDate?) =
        if (handledOn == null) listOf(today) else listOf(today.plusDays(-1), today)

    /**
     * When to look next: the time of the first day that isn't handled and isn't missed, from
     * yesterday on as in [dueDay]. It can be in the past, when today's time has just gone by and today is still due.
     */
    fun nextAt(now: Instant, zone: TimeZone, time: LocalTime, handledOn: LocalDate?): Instant {
        val today = now.toLocalDateTime(zone).date
        val handled = believed(handledOn, today)
        var day = days(today, handled).first()
        while (true) {
            val at = at(day, time, zone)
            if ((handled == null || day > handled) && now < at + MISSED_AFTER) return at
            day = day.plusDays(1)
        }
    }

    /** Cut as the web cuts a day's text before it goes to the server. */
    fun fit(text: String): String {
        if (text.length <= MAX_TEXT_LENGTH) return text
        var cut = MAX_TEXT_LENGTH - 1
        if (text[cut].isLowSurrogate()) cut--
        return text.substring(0, cut) + "…"
    }
}

/** What to do when the notification's time has come. */
data class ReminderDue(
    /** The local day this is for. Mark it handled whether or not there is text. */
    val day: LocalDate,
    /** The text to show, or null when there is nothing to say or the day isn't one of the person's days. */
    val text: String?,
)

/**
 * The daily notification for one person and collection on this device: reads the settings and
 * Today's records from the store, and writes the time and days the person picks. The time and
 * days are in the synced settings record, as on the web, so they are the same on every device.
 * Whether the notification is on is kept by the app, on this device only.
 */
class DailyReminders(
    private val store: RecordStore,
    private val person: RecordSpace,
    private val collection: RecordSpace,
    private val zone: TimeZone = TimeZone.UTC,
    private val recheck: (suspend () -> Unit)? = null,
) {
    init {
        require(person.owner == RecordOwner.Person && collection.owner == RecordOwner.Collection)
    }

    suspend fun settings(): UserSettings = TodayLoader.settings(store, person, zone)

    /** When the settings were last changed on any device, or null when there are none. */
    suspend fun settingsChangedAt(): Instant? =
        store.latestSettings(person, zone)?.let { RecordStamp.read(it.data, zone)?.updatedAt }

    /** What is due now, or null when it isn't time. Loads Today only when it is. */
    suspend fun due(now: Instant, zone: TimeZone, handledOn: LocalDate?, language: String): ReminderDue? {
        val time = DailyReminder.time(settings())
        val day = DailyReminder.dueDay(now, zone, time, handledOn) ?: return null
        val data = TodayLoader(store, person).load(collection, day, zone)
        // Sync can move the time between the cheap due check and loading Today's records.
        val loadedTime = DailyReminder.time(data.settings)
        if (time != loadedTime && DailyReminder.dueDay(now, zone, loadedTime, handledOn) != day) return null
        if (!DailyReminder.wanted(day, data.settings)) return ReminderDue(day, null)
        // After midnight the text is still the one for the day that was due
        val on = if (day == now.toLocalDateTime(zone).date) now else DailyReminder.at(day, loadedTime, zone)
        val text = TodayNotice.days(data, on, zone, 1, language).firstOrNull()?.text
        return ReminderDue(day, text?.let(DailyReminder::fit))
    }

    suspend fun nextAt(now: Instant, zone: TimeZone, handledOn: LocalDate?): Instant =
        DailyReminder.nextAt(now, zone, DailyReminder.time(settings()), handledOn)

    /** Recheck before turning on. The fallback is not a time the person picked. */
    suspend fun ensureTime(): LocalTime = change { current ->
        DailyReminder.parse(current?.data?.get("notifyAt").string) ?: DailyReminder.DEFAULT_TIME
    }

    suspend fun setTime(time: LocalTime, now: Instant) = change {
        write(it, now, "notifyAt", JsonPrimitive(DailyReminder.stored(time)))
    }

    suspend fun setDays(days: NotifyDays, now: Instant) = change {
        write(it, now, "notifyOn", JsonPrimitive(days.name))
    }

    /** As on the web: in weekday order, and null when none is picked. */
    suspend fun setWeekdays(days: Collection<Weekday>, now: Instant) = change {
        // The days are picked from the ones shown, which are none when the record can't be read.
        it?.let { record ->
            val _ = RecordReader(zone).decode<UserSettings>(record.data)
        }
        val chosen = days.distinct().sorted()
        write(it, now, "notifyWeekdays", if (chosen.isEmpty()) JsonNull else JsonArray(chosen.map { JsonPrimitive(it.name) }))
    }

    private suspend fun <T> change(edit: suspend (RawRecord?) -> T): T {
        check(store.settingsReady(person))
        if (person != MainSpaces.person && store.latestSettings(person, zone) == null) {
            // A cached 204 is enough for the alarm, but another device may have created settings since.
            checkNotNull(recheck).invoke()
        }
        return store.withPullLock { edit(store.latestSettings(person, zone)) }
    }

    private suspend fun write(current: RawRecord?, now: Instant, name: String, value: JsonElement) {
        val previous = current?.let { RecordStamp.read(it.data, zone)?.updatedAt }
        val stamp = JsonPrimitive(RecordStamp.text(previous?.let { SyncRules.nextUpdatedAt(it, now) } ?: now))
        if (current != null) {
            val edits = listOf(
                JsonEdit.Set(listOf(JsonStep.Field(name)), value),
                JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), stamp),
            )
            checkNotNull(store.edit(current.key, edits))
            return
        }
        val record = JsonObject(
            mapOf("id" to JsonPrimitive(SETTINGS_ID), name to value, "createdAt" to stamp, "updatedAt" to stamp),
        )
        store.saveLocal(listOf(RawRecord.read(person, RecordKinds.settings.name, record.toString())))
    }
}
