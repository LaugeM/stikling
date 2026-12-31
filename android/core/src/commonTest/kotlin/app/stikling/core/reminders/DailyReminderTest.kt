package app.stikling.core.reminders

import app.stikling.core.goldenVectors
import app.stikling.core.model.NotifyDays
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.model.UserSettings
import app.stikling.core.model.Weekday
import app.stikling.core.settings.ClockStyle
import app.stikling.core.settings.saveSetting
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.SyncState
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** Records in memory, read as often as asked. Only what the reminder uses. */
private class ReminderStore : RecordStore {
    override suspend fun <T> withPullLock(block: suspend () -> T): T = block()

    val records = mutableMapOf<RecordKey, RawRecord>()
    val saved = mutableListOf<RecordKey>()

    fun put(space: RecordSpace, kind: String, json: JsonObject) {
        val record = RawRecord.read(space, kind, json.toString())
        records[record.key] = record
    }

    override suspend fun list(space: RecordSpace, kind: String) =
        records.values.filter { it.key.space == space && it.key.kind == kind }.sortedBy { it.key.id }
    override suspend fun find(key: RecordKey) = records[key]
    override suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord? {
        val changed = records[key]?.edit(edits) ?: return null
        records[key] = changed
        saved += key
        return changed
    }
    override suspend fun saveLocal(records: List<RawRecord>) {
        records.forEach { this.records[it.key] = it; saved += it.key }
    }
    override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
        list(space, kind).filter { it.key.id in ids }
    override suspend fun saveFromServer(copies: List<ServerCopy>): Nothing = error("Unexpected save")
    override suspend fun pending(space: RecordSpace, kinds: Set<String>, max: Int, after: RecordKey?): Nothing =
        error("Unexpected pending")
    override suspend fun isPending(key: RecordKey): Nothing = error("Unexpected isPending")
    override suspend fun markSent(sent: List<PendingChange>): Nothing = error("Unexpected markSent")
    override suspend fun queueAll(space: RecordSpace): Nothing = error("Unexpected queueAll")
    override suspend fun syncState(space: RecordSpace): Nothing = error("Unexpected syncState")
    override suspend fun saveSyncState(space: RecordSpace, state: SyncState): Nothing = error("Unexpected saveSyncState")
    override suspend fun directory(personId: String): Nothing = error("Unexpected directory")
    override suspend fun saveDirectory(directory: CollectionDirectory): Nothing = error("Unexpected saveDirectory")
}

class DailyReminderTest {
    private val utc = TimeZone.UTC
    private val eight = LocalTime(8, 0)
    private val day = LocalDate(2026, 11, 2) // a Monday
    private val person = MainSpaces.person
    private val collection = RecordSpace(RecordOwner.Collection, "collection")

    @Test
    fun readsAndWritesTheTimeAsTheWebDoes() {
        assertEquals(LocalTime(8, 0), DailyReminder.parse("08:00:00"))
        assertEquals(LocalTime(21, 45), DailyReminder.parse("21:45"))
        assertEquals(LocalTime(7, 15), DailyReminder.parse("07:20:00"))
        assertNull(DailyReminder.parse("8 o'clock"))
        assertNull(DailyReminder.parse(null))
        assertEquals(eight, DailyReminder.time(UserSettings()))
        assertEquals(eight, DailyReminder.time(UserSettings(notifyAt = "broken")))
        assertEquals("06:30:00", DailyReminder.stored(LocalTime(6, 40)))
    }

    @Test
    fun changingTheDisplayClockDoesNotMoveTheNextReminder() = runTest {
        val store = ReminderStore()
        val reminders = DailyReminders(store, person, collection)
        val now = Instant.parse("2026-11-02T00:00:00Z")
        val context = WriteContext(person, now, utc, null) { error("Settings have a fixed id") }

        // Settings offers quarter hours. The setter also accepts 13:05 and saves 13:00, as on the web.
        for ((time, stored) in listOf(
            LocalTime(0, 0) to "00:00:00", LocalTime(12, 0) to "12:00:00", LocalTime(13, 5) to "13:00:00",
        )) {
            reminders.setTime(time, now)
            for (clock in listOf(ClockStyle.TwelveHour, ClockStyle.TwentyFourHour)) {
                assertTrue(store.saveSetting(context, recheck = null) { setClock(clock) })
                val row = store.records.values.single().data
                assertEquals(JsonPrimitive(clock.name), row.webField("clock"))
                assertEquals(JsonPrimitive(stored), row.webField("notifyAt"))
                assertEquals(Instant.parse("2026-11-02T${stored}Z"), reminders.nextAt(now, utc, handledOn = null))
            }
        }
    }

    @Test
    fun aClockChangeDoesNotRewriteAnExistingOffMenuTime() = runTest {
        val store = ReminderStore()
        store.put(person, "settings", buildJsonObject { put("id", SETTINGS_ID); put("notifyAt", "13:05:00") })
        val reminders = DailyReminders(store, person, collection)
        val now = Instant.parse("2026-11-02T00:00:00Z")
        val next = reminders.nextAt(now, utc, null)
        val context = WriteContext(person, now, utc, null) { error("Settings have a fixed id") }

        for (clock in listOf(ClockStyle.TwelveHour, ClockStyle.TwentyFourHour)) {
            assertTrue(store.saveSetting(context, recheck = null) { setClock(clock) })
            assertEquals(JsonPrimitive("13:05:00"), store.records.values.single().data.webField("notifyAt"))
            assertEquals(next, reminders.nextAt(now, utc, null))
        }
    }

    @Test
    fun wantedDaysFollowTheSettings() {
        assertTrue(DailyReminder.wanted(day, UserSettings()))
        assertTrue(DailyReminder.wanted(day, UserSettings(notifyOn = NotifyDays.RoundDays, roundDays = listOf(Weekday.Monday))))
        assertFalse(DailyReminder.wanted(day, UserSettings(notifyOn = NotifyDays.RoundDays, roundDays = listOf(Weekday.Tuesday))))
        assertFalse(DailyReminder.wanted(day, UserSettings(notifyOn = NotifyDays.RoundDays)))
        assertTrue(DailyReminder.wanted(day, UserSettings(notifyOn = NotifyDays.Picked, notifyWeekdays = listOf(Weekday.Monday))))
        assertFalse(DailyReminder.wanted(day, UserSettings(notifyOn = NotifyDays.Picked)))
    }

    @Test
    fun aDayIsDueFromItsTimeForTwoHours() {
        val at = Instant.parse("2026-11-02T08:00:00Z")
        assertNull(DailyReminder.dueDay(at - 1.minutes, utc, eight, null))
        assertEquals(day, DailyReminder.dueDay(at, utc, eight, null))
        assertEquals(day, DailyReminder.dueDay(at + 119.minutes, utc, eight, LocalDate(2026, 11, 1)))
        assertNull(DailyReminder.dueDay(at + 2.hours, utc, eight, null))
        assertNull(DailyReminder.dueDay(at + 1.hours, utc, eight, day))
    }

    @Test
    fun theNextTimeSkipsHandledAndMissedDays() {
        val today = Instant.parse("2026-11-02T08:00:00Z")
        val tomorrow = Instant.parse("2026-11-03T08:00:00Z")
        assertEquals(today, DailyReminder.nextAt(today - 3.hours, utc, eight, null))
        // Just after the time, today is still due, so the time already gone is the answer
        assertEquals(today, DailyReminder.nextAt(today + 30.minutes, utc, eight, null))
        assertEquals(tomorrow, DailyReminder.nextAt(today + 30.minutes, utc, eight, day))
        assertEquals(tomorrow, DailyReminder.nextAt(today + 2.hours, utc, eight, null))
        // A time zone ahead of UTC: 08:00 in +01:00 is 07:00Z
        assertEquals(Instant.parse("2026-11-02T07:00:00Z"),
            DailyReminder.nextAt(Instant.parse("2026-11-02T05:00:00Z"), TimeZone.of("+01:00"), eight, null))
    }

    @Test
    fun aDayHandledByAClockThatWasAheadIsForgotten() {
        val now = Instant.parse("2026-11-02T08:05:00Z")
        val ahead = LocalDate(2027, 5, 1)
        assertEquals(day, DailyReminder.dueDay(now, utc, eight, ahead))
        assertEquals(Instant.parse("2026-11-02T08:00:00Z"), DailyReminder.nextAt(now, utc, eight, ahead))
        // One day ahead still counts, as it can be after travelling west
        val tomorrow = LocalDate(2026, 11, 3)
        assertNull(DailyReminder.dueDay(now, utc, eight, tomorrow))
        assertEquals(Instant.parse("2026-11-04T08:00:00Z"), DailyReminder.nextAt(now, utc, eight, tomorrow))
    }

    @Test
    fun aLateEveningTimeIsStillDueAfterMidnight() {
        val late = LocalTime(23, 45)
        val before = LocalDate(2026, 11, 1)
        val at = Instant.parse("2026-11-02T23:45:00Z")
        assertEquals(day, DailyReminder.dueDay(at + 20.minutes, utc, late, before))
        assertEquals(at, DailyReminder.nextAt(at + 20.minutes, utc, late, before))
        assertNull(DailyReminder.dueDay(at + 2.hours, utc, late, before))
        assertEquals(at + 24.hours, DailyReminder.nextAt(at + 2.hours, utc, late, before))
        // Handled before midnight, or turned on for the first time after it
        assertNull(DailyReminder.dueDay(at + 20.minutes, utc, late, day))
        assertNull(DailyReminder.dueDay(at + 20.minutes, utc, late, null))
        assertEquals(at + 24.hours, DailyReminder.nextAt(at + 20.minutes, utc, late, null))
    }

    @Test
    fun aTextShownAfterMidnightIsForTheDayItWasDue() = runTest {
        val store = ReminderStore()
        store.put(person, "settings", buildJsonObject {
            put("id", SETTINGS_ID)
            put("notifyAt", "23:45:00")
            put("notifyOn", "Picked")
            putJsonArray("notifyWeekdays") { add("Monday") }
        })
        store.put(collection, "plants", buildJsonObject {
            put("id", "550e8400-e29b-41d4-a716-446655440000")
            put("nickname", "Fern")
            put("quarantinedSince", "2026-10-01")
        })
        val reminders = DailyReminders(store, person, collection)
        val before = LocalDate(2026, 11, 1)
        val onTime = reminders.due(Instant.parse("2026-11-02T23:45:00Z"), utc, before, "en")
        assertNotNull(onTime?.text)
        assertEquals(onTime, reminders.due(Instant.parse("2026-11-03T00:05:00Z"), utc, before, "en"))
    }

    @Test
    fun aLanguageThatSyncedWhileTheAppWasClosedIsUsedForTheDailyNotice() = runTest {
        val store = ReminderStore()
        store.put(collection, "plants", buildJsonObject {
            put("id", "550e8400-e29b-41d4-a716-446655440000")
            put("nickname", "Fern")
            put("quarantinedSince", "2026-10-01")
        })
        val reminders = DailyReminders(store, person, collection)
        val now = Instant.parse("2026-11-02T08:05:00Z")
        val english = assertNotNull(reminders.due(now, utc, null, "en")?.text)
        val danish = assertNotNull(reminders.due(now, utc, null, "da")?.text)
        assertNotEquals(english, danish)
        // The alarm is the first process entry after another device changed the language.
        store.put(person, "settings", buildJsonObject { put("id", SETTINGS_ID); put("language", "da") })
        assertEquals(danish, reminders.due(now, utc, null, "en")?.text)
        store.put(person, "settings", buildJsonObject { put("id", SETTINGS_ID); put("language", "en") })
        assertEquals(english, reminders.due(now, utc, null, "da")?.text)
        // A newer language that this app cannot show falls back to the phone.
        store.put(person, "settings", buildJsonObject { put("id", SETTINGS_ID); put("language", "sv") })
        assertEquals(danish, reminders.due(now, utc, null, "da")?.text)
    }

    @Test
    fun aLongTextIsCutAsForTheServer() {
        assertEquals("short", DailyReminder.fit("short"))
        val cut = DailyReminder.fit("a".repeat(500))
        assertEquals(400, cut.length)
        assertTrue(cut.endsWith("…"))
        // Never between the two halves of an emoji
        val emoji = DailyReminder.fit("a".repeat(398) + "🌱" + "b".repeat(10))
        assertEquals("a".repeat(398) + "…", emoji)
    }

    @Test
    fun turningOnUsesEightWithoutSavingIt() = runTest {
        val store = ReminderStore()
        val reminders = DailyReminders(store, person, collection)
        val now = Instant.parse("2026-11-02T10:00:00Z")
        assertEquals(eight, reminders.ensureTime())
        assertTrue(store.records.isEmpty())
        reminders.setTime(LocalTime(19, 30), now)
        val saved = store.records.values.single().data
        assertEquals(SETTINGS_ID, saved["id"]!!.jsonPrimitive.content)
        assertEquals("19:30:00", saved["notifyAt"]!!.jsonPrimitive.content)
        assertEquals("2026-11-02T10:00:00.0000000+00:00", saved["updatedAt"]!!.jsonPrimitive.content)
        assertEquals(saved["createdAt"], saved["updatedAt"])

        store.saved.clear()
        assertEquals(LocalTime(19, 30), reminders.ensureTime())
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun changesKeepTheRestOfTheSettings() = runTest {
        val store = ReminderStore()
        store.put(person, "settings", buildJsonObject {
            put("id", SETTINGS_ID)
            put("theme", "Dark")
            putJsonArray("roundDays") { add("Monday") }
            putJsonObject("futureField") { put("kept", true) }
            put("updatedAt", "2026-10-01T00:00:00.0000000+00:00")
        })
        val reminders = DailyReminders(store, person, collection)
        val now = Instant.parse("2026-11-02T10:00:00Z")
        reminders.setDays(NotifyDays.Picked, now)
        reminders.setWeekdays(listOf(Weekday.Friday, Weekday.Monday, Weekday.Friday), now)
        val saved = store.records.values.single().data
        assertEquals("Dark", saved["theme"]!!.jsonPrimitive.content)
        assertEquals(buildJsonObject { put("kept", true) }, saved["futureField"])
        assertEquals("Picked", saved["notifyOn"]!!.jsonPrimitive.content)
        assertEquals(JsonArray(listOf(JsonPrimitive("Monday"), JsonPrimitive("Friday"))), saved["notifyWeekdays"])
        // The second edit in the same tick advances the stamp, as on the web.
        assertEquals("2026-11-02T10:00:00.0000001+00:00", saved["updatedAt"]!!.jsonPrimitive.content)
        assertNull(saved["createdAt"])

        reminders.setWeekdays(emptyList(), now)
        assertEquals(JsonNull, store.records.values.single().data["notifyWeekdays"])
        val settings = reminders.settings()
        assertEquals(NotifyDays.Picked, settings.notifyOn)
        assertEquals(listOf(Weekday.Monday), settings.roundDays)
    }

    @Test
    fun weekdaysStoredAsNumbersAreReadAndOneWithoutANameStays() = runTest {
        val store = ReminderStore()
        store.put(person, "settings", buildJsonObject {
            put("id", SETTINGS_ID)
            putJsonArray("notifyWeekdays") { add(0); add(9) }
        })
        val reminders = DailyReminders(store, person, collection)
        assertEquals(listOf(Weekday.Monday), reminders.settings().notifyWeekdays)
        reminders.setWeekdays(listOf(Weekday.Monday, Weekday.Friday), Instant.parse("2026-11-02T10:00:00Z"))
        assertEquals("""["Monday","Friday",9]""", store.records.values.single().data["notifyWeekdays"].toString())
    }

    @Test
    fun aTimeMovedLaterWhileReadingTodayDoesNotHandleTheOldAlarm() = runTest {
        val records = ReminderStore()
        fun setTime(text: String) = records.put(person, "settings", buildJsonObject {
            put("id", SETTINGS_ID)
            put("notifyAt", text)
        })
        setTime("08:00:00")
        var settingsReads = 0
        val changing = object : RecordStore by records {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                if (space == person && kind == "settings" && ++settingsReads == 2) setTime("09:00:00")
                return records.list(space, kind)
            }
        }
        val reminders = DailyReminders(changing, person, collection)
        val oldAlarm = Instant.parse("2026-11-02T08:05:00Z")
        assertNull(reminders.due(oldAlarm, utc, null, "en"))
        assertEquals(Instant.parse("2026-11-02T09:00:00Z"), reminders.nextAt(oldAlarm, utc, null))
        assertEquals(day, reminders.due(Instant.parse("2026-11-02T09:00:00Z"), utc, null, "en")?.day)
    }

    @Test
    fun nothingDueMeansNoText() = runTest {
        val store = ReminderStore()
        val reminders = DailyReminders(store, person, collection)
        val now = Instant.parse("2026-11-02T08:05:00Z")
        assertNull(reminders.due(now - 1.hours, utc, null, "en"))
        assertEquals(ReminderDue(day, null), reminders.due(now, utc, null, "en"))
        assertNull(reminders.due(now, utc, day, "en"))
    }

    @Test
    fun aDayThatIsNotPickedHasNoText() = runTest {
        val store = ReminderStore()
        store.put(person, "settings", buildJsonObject {
            put("id", SETTINGS_ID)
            put("notifyOn", "Picked")
            putJsonArray("notifyWeekdays") { add("Tuesday") }
        })
        store.put(collection, "plants", buildJsonObject {
            put("id", "550e8400-e29b-41d4-a716-446655440000")
            put("nickname", "Fern")
            put("quarantinedSince", "2026-10-01")
        })
        val reminders = DailyReminders(store, person, collection)
        val monday = Instant.parse("2026-11-02T08:05:00Z")
        assertEquals(ReminderDue(day, null), reminders.due(monday, utc, null, "en"))
        val tuesday = reminders.due(monday + 24.hours, utc, day, "en")
        assertNotNull(tuesday?.text)
    }

    /** At the vector's time, the text is the first day of TodayNotice's golden vectors, in each language. */
    @Test
    fun theTextIsTheWebsNotice() = runTest {
        val cases = Json.parseToJsonElement(goldenVectors("today-notice")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val input = case.getValue("input").jsonObject
            val now = Instant.parse(input.getValue("now").jsonPrimitive.content)
            val today = now.toString().substring(0, 10)
            val time = now.toString().substring(11, 16)
            val store = ReminderStore()
            val records = input.getValue("collection").jsonObject
            val settings = records["settings"]?.jsonObject ?: buildJsonObject { put("id", SETTINGS_ID) }
            store.put(person, "settings", JsonObject(settings + ("notifyAt" to JsonPrimitive("$time:00"))))
            for ((kind, rows) in records) if (kind != "settings") rows.jsonArray.forEach { store.put(collection, kind, it.jsonObject) }
            for (language in listOf("en", "da")) {
                val expected = case.getValue("expected").jsonObject.getValue(language).jsonArray.map { it.jsonObject }
                    .firstOrNull { it.getValue("day").jsonPrimitive.content == today }?.getValue("text")?.jsonPrimitive?.content
                val due = DailyReminders(store, person, collection).due(now, utc, null, language)
                assertEquals(LocalDate.parse(today), due?.day, name)
                assertEquals(expected, due!!.text, "$name ($language)")
            }
        }
    }
}
