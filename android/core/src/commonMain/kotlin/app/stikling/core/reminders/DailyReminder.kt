package app.stikling.core.reminders

import app.stikling.core.sync.RecordStamp
import app.stikling.core.care.plusDays
import app.stikling.core.model.NotifyDays
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.model.UserSettings
import app.stikling.core.model.Weekday
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.settingsReady
import app.stikling.core.today.TodayLoader
import app.stikling.core.today.TodayNotice
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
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
     * A local time as a moment. A time that doesn't exist because the clocks jump forward moves on
     * by the jump (an hour in Denmark). A time that comes twice when they go back is the second
     * one, as .NET's TimeZoneInfo takes it on the server.
     */
    fun at(day: LocalDate, time: LocalTime, zone: TimeZone): Instant {
        val local = LocalDateTime(day, time)
        val first = local.toInstant(zone)
        val later = first + 1.hours
        return if (later.toLocalDateTime(zone) == local) later else first
    }

    /**
     * The day whose notification is due now: today, from its time until [MISSED_AFTER] later,
     * unless today was already handled (shown, or skipped because there was nothing to say).
     */
    fun dueDay(now: Instant, zone: TimeZone, time: LocalTime, handledOn: LocalDate?): LocalDate? {
        val today = now.toLocalDateTime(zone).date
        if (handledOn != null && handledOn >= today) return null
        val at = at(today, time, zone)
        return today.takeIf { now >= at && now < at + MISSED_AFTER }
    }

    /**
     * When to look next: the time of the first day from today on that isn't handled and isn't
     * missed. It can be in the past, when today's time has just gone by and today is still due.
     */
    fun nextAt(now: Instant, zone: TimeZone, time: LocalTime, handledOn: LocalDate?): Instant {
        var day = now.toLocalDateTime(zone).date
        while (true) {
            val at = at(day, time, zone)
            if ((handledOn == null || day > handledOn) && now < at + MISSED_AFTER) return at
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
) {
    init {
        require(person.owner == RecordOwner.Person && collection.owner == RecordOwner.Collection)
    }

    private val key = RecordKey(person, RecordKinds.settings.name, SETTINGS_ID)

    suspend fun settings(): UserSettings = TodayLoader.settings(store, person, TimeZone.UTC)

    /** What is due now, or null when it isn't time. Loads Today only when it is. */
    suspend fun due(now: Instant, zone: TimeZone, handledOn: LocalDate?, language: String): ReminderDue? {
        val time = DailyReminder.time(settings())
        val day = DailyReminder.dueDay(now, zone, time, handledOn) ?: return null
        val data = TodayLoader(store, person).load(collection, day, zone)
        if (!DailyReminder.wanted(day, data.settings)) return ReminderDue(day, null)
        val text = TodayNotice.days(data, now, zone, 1, language).firstOrNull()?.text
        return ReminderDue(day, text?.let(DailyReminder::fit))
    }

    suspend fun nextAt(now: Instant, zone: TimeZone, handledOn: LocalDate?): Instant =
        DailyReminder.nextAt(now, zone, DailyReminder.time(settings()), handledOn)

    /** Sets 08:00 when no time has been picked on any device yet, as turning on does on the web. */
    suspend fun ensureTime(now: Instant): LocalTime {
        DailyReminder.parse(settings().notifyAt)?.let { return it }
        write(now, "notifyAt" to JsonPrimitive(DailyReminder.stored(DailyReminder.DEFAULT_TIME)))
        return DailyReminder.DEFAULT_TIME
    }

    suspend fun setTime(time: LocalTime, now: Instant) =
        write(now, "notifyAt" to JsonPrimitive(DailyReminder.stored(time)))

    suspend fun setDays(days: NotifyDays, now: Instant) =
        write(now, "notifyOn" to JsonPrimitive(days.name))

    /** As on the web: in weekday order, and null when none is picked. */
    suspend fun setWeekdays(days: Collection<Weekday>, now: Instant) {
        val chosen = days.distinct().sorted()
        write(now, "notifyWeekdays" to if (chosen.isEmpty()) JsonNull else JsonArray(chosen.map { JsonPrimitive(it.name) }))
    }

    // Edits only the named fields, so the rest of the record, fields this version doesn't know
    // included, stays as it is. A device that has never saved a setting gets a new record.
    private suspend fun write(now: Instant, vararg fields: Pair<String, JsonElement>) {
        // Creating a newer, partial record before the first pull would overwrite the other settings.
        check(store.settingsReady(person))
        val stamp = JsonPrimitive(RecordStamp.text(now))
        val edits = fields.map { (name, value) -> JsonEdit.Set(listOf(JsonStep.Field(name)), value) } +
            JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), stamp)
        if (store.edit(key, edits) != null) return
        val record = JsonObject(
            mapOf("id" to JsonPrimitive(SETTINGS_ID)) + fields + mapOf("createdAt" to stamp, "updatedAt" to stamp),
        )
        store.saveLocal(listOf(RawRecord.read(person, key.kind, record.toString())))
    }
}
