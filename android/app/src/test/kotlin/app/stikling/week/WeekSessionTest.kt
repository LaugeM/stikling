package app.stikling.week

import app.stikling.core.settings.DateStyle
import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import app.stikling.storage.contract.MemoryRecordStore
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.Assert.*
import org.junit.Test

class WeekSessionTest {
    private val date = LocalDate(2026, 4, 20)
    private val clock = object : Clock { override fun now() = Instant.parse("2026-04-20T14:00:00Z") }
    private val space = MainSpaces.collection
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private val memory = MemoryRecordStore()
    private var locked = false
    private var calls = 0
    private var afterSave: () -> Unit = {}
    private var failOn = 0
    private var open = true
    private var notified = 0
    private val store = object : RecordStore by memory {
        override suspend fun <T> withPullLock(block: suspend () -> T): T = memory.withPullLock {
            locked = true
            try { block() } finally { locked = false }
        }
        override suspend fun saveLocal(records: List<RawRecord>) {
            if (++calls == failOn) error("synthetic write interruption")
            memory.saveLocal(records)
            afterSave()
        }
    }
    private var journal = WeekLogReceipt()
    private val receipts = object : WeekReceipts {
        override var pending: WeekSignal? = null
        override fun read() = journal
        override var companions = emptySet<String>()
        override fun replace(receipt: WeekLogReceipt, companions: Set<String>) {
            journal = receipt
            this.companions = companions
        }
    }
    private fun session(role: CollectionRole = CollectionRole.Editor) = WeekSession(store,
        if (role == CollectionRole.Editor) ActiveRecords() else ActiveRecords(Login("synthetic"), personId = id(8), role = role),
        clock, TimeZone.UTC, { open }, receipts) { assertFalse(locked); notified++ }
    @Test fun loadingAcrossNewYearUsesTheSameLocalDayForLabelsAndCalendar() = runBlocking {
        seed()
        val zone = TimeZone.of("+01:00")
        val end = Instant.parse("2026-12-31T22:59:59Z")
        val start = Instant.parse("2026-12-31T23:00:00Z")
        for (flowers in listOf(false, true)) {
            var n = 0
            val crossing = object : Clock { override fun now() = if (n++ == 0) end else start }
            val s = WeekSession(store, ActiveRecords(), crossing, zone, { true }, receipts) {}
            val view = s.snapshot(flowers, "en")
            assertEquals(LocalDate(2026, 12, 31), view.today)
            if (flowers) assertEquals(1, view.flowers!!.nextMonth)
            else assertEquals(view.today, view.week!!.days.first().day)
        }
    }

    @Test fun markingAcrossLocalMidnightWritesOnTheDayActuallyValidated() = runBlocking {
        seed()
        val zone = TimeZone.of("+01:00")
        var n = 0
        val crossing = object : Clock {
            override fun now() = Instant.parse(if (n++ == 0) "2026-12-31T22:59:59Z" else "2026-12-31T23:00:00Z")
        }
        val s = WeekSession(store, ActiveRecords(), crossing, zone, { true }, receipts) {}
        val key = WeekTick(id(1), id(30))
        s.mark(LocalDate(2026, 12, 31), setOf(key), "en", "midnight", mapOf(key to WeekAction(care = "Rotated")))
        val saved = memory.find(RecordKey(space, "careLogs", journal.care.single()))!!
        assertEquals("2026-12-31", saved.data["occurredOn"].toString().trim('"'))
    }

    @Test fun travellingOnTheSameCivilDateInvalidatesTheWeekForecast() = runBlocking {
        row("plants", 1, """"nickname":"Fern","createdAt":"2027-01-02T00:30:00Z","status":"Active"""")
        row("careIntervals", 30, """"kind":"Rotated","every":3,"unit":"Days","startsOn":"2026-12-01"""")
        val instant = Instant.parse("2027-01-03T19:00:00Z")
        val c = object : Clock { override fun now() = instant }
        val utc = TimeZone.UTC
        val newZone = TimeZone.of("-08:00")
        val snapshot = WeekSession(store, ActiveRecords(), c, utc, { true }, receipts) {}.snapshot(false, "en")
        val recalculated = WeekSession(store, ActiveRecords(), c, newZone, { true }, receipts) {}.snapshot(false, "en")
        assertEquals(snapshot.today, recalculated.today)
        assertEquals(LocalDate(2027, 1, 5), snapshot.week!!.days.single { it.care.isNotEmpty() }.day)
        assertEquals(LocalDate(2027, 1, 4), recalculated.week!!.days.single { it.care.isNotEmpty() }.day)
        assertFalse(snapshot.needsReload(instant, utc))
        assertTrue("A zone may change the due day without changing today's date", snapshot.needsReload(instant, newZone))
    }

    @Test fun bothCalendarsUseTheLatestActivePersonsDateOrder() = runBlocking {
        seed()
        val secondPerson = RecordSpace(RecordOwner.Person, id(8))
        suspend fun setStyle(person: RecordSpace, number: Int, date: String, style: String) {
            memory.saveLocal(listOf(RawRecord.read(person, "settings",
                """{"id":"${id(number)}","DATES":"$style","updatedAt":"${date}T08:00:00Z"}""")))
        }
        setStyle(MainSpaces.person, 95, "2026-04-21", "YearFirst")
        setStyle(secondPerson, 96, "2026-04-22", "MonthFirst")
        // A later person has a different setting in the same store. Viewer can read flowers, not Week.
        for (f in listOf(false, true)) {
            assertEquals(DateStyle.YearFirst, session().snapshot(f, "da").dateStyle)
            assertEquals(DateStyle.MonthFirst, session(CollectionRole.Helper).snapshot(f, "en").dateStyle)
        }
        assertEquals(DateStyle.MonthFirst, session(CollectionRole.Viewer).snapshot(true, "en").dateStyle)
        setStyle(MainSpaces.person, 95, "2026-04-23", "MonthFirst")
        assertEquals(DateStyle.MonthFirst, session().snapshot(false, "da").dateStyle)
    }

    @Test fun theHeadingAndFloweringSinceDateFollowThePersonsStyleAtNewYear() {
        val date = LocalDate(2026, 12, 31)
        for ((language, longPattern, ordinary, monthFirst) in listOf(
            DateExample("en", "EEEE d MMMM", "Thursday 31 December", "Thursday, December 31"),
            DateExample("da", "EEEE 'den' d. MMMM", "torsdag den 31. december", "torsdag, december 31"))) {
            assertEquals(ordinary, weekDate(date, WeekDateKind.LongDay, DateStyle.DayFirst, longPattern, language))
            assertEquals(monthFirst, weekDate(date, WeekDateKind.LongDay, DateStyle.MonthFirst, longPattern, language))
            // Web retains a long weekday with a full month and no year in YearFirst.
            assertEquals(ordinary, weekDate(date, WeekDateKind.LongDay, DateStyle.YearFirst, longPattern, language))
            val dayYear = if (language == "da") "d. MMM yyyy" else "d MMM yyyy"
            assertEquals("2026-12-31", weekDate(date, WeekDateKind.DayYear, DateStyle.YearFirst, dayYear, language))
            assertEquals("12-31", weekDate(date, WeekDateKind.ShortDay, DateStyle.YearFirst, "d MMM", language))
            val month = if (language == "da") "december 2026" else "December 2026"
            for (style in DateStyle.entries) assertEquals(month, weekDate(date, WeekDateKind.MonthYear, style, "MMMM yyyy", language))
        }
    }

    private data class DateExample(val language: String, val longPattern: String, val ordinary: String, val monthFirst: String)

    // A direct session test acts like a sheet that has just read its choices.
    private suspend fun WeekSession.mark(day: LocalDate, ticks: Set<WeekTick>, lang: String, token: String) =
        mark(day, ticks, lang, token, week(lang).days.firstOrNull { it.day == day }?.actions().orEmpty())

    private suspend fun row(kind: String, n: Int, fields: String) {
        memory.saveLocal(listOf(RawRecord.read(space, kind, """{"id":"${id(n)}",$fields}""")))
    }
    private suspend fun seed() {
        row("plants", 1, """"nickname":"Fern","createdAt":"2024-04-20T12:00:00Z","status":"Active"""".trimIndent())
        // The watering reminder is a personal setting, not a row in a collection.
        for (person in listOf(MainSpaces.person, RecordSpace(RecordOwner.Person, id(8)))) {
            memory.saveLocal(listOf(RawRecord.read(person, "settings",
                """{"id":"${id(99)}","wateringReminder":true,"updatedAt":"2026-04-20T08:00:00Z"}""")))
        }
        for ((i, d) in listOf("2026-04-13","2026-04-06","2026-03-30","2026-03-23").withIndex()) {
            row("careLogs", 301+i, """"kind":"Watered","plantId":"${id(1)}","occurredOn":"$d"""")
        }
        row("careIntervals", 30, """"kind":"Rotated","every":1,"unit":"Days","startsOn":"2026-04-19"""")
    }

    @Test fun failedDaySavesNeitherStepAndRetryDoesNotDuplicate() = runBlocking {
        seed()
        val s = session()
        val day = s.week("en").days.first()
        val both = WeekPageRules.initialTicks(day, date)
        assertEquals(2, both.size)
        failOn = 1
        assertTrue(runCatching { s.mark(date, both, "en", "one") }.isFailure)
        assertEquals(0, s.receipt().count)
        // Recreated session: same selected sheet, same operation token, persistent journal.
        val next = session()
        next.mark(date, both, "en", "one")
        next.mark(date, both, "en", "one")
        assertEquals(2, next.receipt().count)
        assertEquals(2, calls)
        failOn = 3
        assertTrue(runCatching { next.undo() }.isFailure)
        assertEquals(2, next.receipt().count)
        next.undo()
        assertEquals(0, next.receipt().count)
        assertEquals(2, notified)
    }

    @Test fun concurrentDoubleTapLogsOneAndDeletedSelectionsNeverWrite() = runBlocking {
        seed()
        val s = session()
        val tick = WeekTick(id(1), id(30))
        coroutineScope { repeat(2) { launch { s.mark(date, setOf(tick), "en", "same") } } }
        assertEquals(1, s.receipt().count)
        assertEquals(1, calls)
        s.undo()
        row("plants", 1, """"status":"Active","nickname":"Fern","deletedAt":"2026-04-20T14:01:00Z"""")
        assertTrue(runCatching { s.mark(date, setOf(tick), "en", "fresh") }.isFailure)
        assertEquals(2, calls)
    }

    @Test fun overlappingIntervalsChooseTheOneInTheForecastAndNeverWriteTheOther() = runBlocking {
        seed()
        row("careIntervals", 31, """"kind":"Rotated","every":1,"unit":"Days","startsOn":"2026-04-19"""")
        val opts = setOf(WeekTick(id(1), id(30)), WeekTick(id(1), id(31)))
        val s = session()
        val chosen = WeekPageRules.initialTicks(s.week("en").days.first(), date).intersect(opts)
        assertEquals(1, chosen.size)
        assertTrue(runCatching { s.mark(date, opts - chosen, "en", "not-current") }.isFailure)
        s.mark(date, chosen, "en", "current")
        session().mark(date, chosen, "en", "current")
        assertEquals(1, calls)
        assertEquals(1, s.receipt().count)
    }

    @Test fun viewerCanReadFloweringOnlyAndHelperCanMarkOwnCareWithoutOpeningAway() = runBlocking {
        seed()
        val viewer = session(CollectionRole.Viewer)
        assertTrue(viewer.flowers("da").showsEmpty)
        assertTrue(runCatching { viewer.week("da") }.isFailure)
        assertTrue(runCatching { viewer.mark(date, setOf(WeekTick(id(1))), "da", "blocked") }.isFailure)
        val helper = session(CollectionRole.Helper)
        assertFalse(helper.week("da").offersGoingAway)
        helper.mark(date, setOf(WeekTick(id(1))), "da", "helper")
        assertEquals(1, helper.receipt().count)
        helper.undo()
        open = false
        assertTrue(runCatching { helper.mark(date, setOf(WeekTick(id(1))), "da", "stale") }.isFailure)
        assertEquals(2, calls)
    }

    @Test fun undoLeavesOtherFeedsAndLaterCorrectionsAlone() = runBlocking {
        seed()
        val s = session()
        s.mark(date, setOf(WeekTick(id(1)), WeekTick(id(1), id(30))), "en", "visit")
        val care = journal.care.single()
        val stamp = clock.now().toString()
        row("careLogs", 400, """"plantId":"${id(1)}","kind":"Fertilised","feedId":"${id(25)}",
            "occurredOn":"$date","createdAt":"$stamp","updatedAt":"$stamp"""")
        val key = RecordKey(space, "careLogs", care)
        val original = checkNotNull(memory.find(key))
        val corrected = RawRecord.read(space, "careLogs",
            """{"id":"$care","plantId":"${id(1)}","kind":"Rotated","notes":"Corrected",
                "createdAt":"$stamp","updatedAt":"2026-04-20T14:01:00Z"}""")
        assertNotEquals(original.json, corrected.json)
        memory.saveLocal(listOf(corrected))
        assertEquals(1, s.receipt().count)
        s.undo()
        assertEquals(corrected.json, memory.find(key)?.json)
        assertFalse(checkNotNull(memory.find(RecordKey(space, "careLogs", id(400)))).isDeleted())
        assertEquals(0, s.receipt().count)
    }

    @Test fun markAndUndoStillScheduleTheirCommittedCollectionAfterItIsLeft() = runBlocking {
        seed()
        val s = session()
        afterSave = { open = false }
        s.mark(date, setOf(WeekTick(id(1), id(30))), "en", "left")
        assertEquals("The old collection still needs to send its new log.", 1, notified)
        open = true
        assertEquals(1, s.receipt().count)
        s.undo()
        assertEquals("The old collection still needs to send its deletion.", 2, notified)
        open = true
        assertEquals(0, s.receipt().count)
    }

    @Test fun anAcknowledgementLostAfterMarkOrUndoStillSchedulesEachChange() = runBlocking {
        seed()
        val ticks = setOf(WeekTick(id(1), id(30)))
        val s = session()
        afterSave = { error("The synthetic acknowledgement was lost after commit.") }
        assertTrue(runCatching { s.mark(date, ticks, "en", "ack") }.isFailure)
        afterSave = {}
        val reopened = session()
        reopened.mark(date, ticks, "en", "ack")
        assertEquals(1, calls)
        assertEquals(1, reopened.receipt().count)
        assertEquals("Mark must schedule the committed row, without writing it twice.", 1, notified)
        afterSave = { error("The synthetic acknowledgement was lost after undo.") }
        assertTrue(runCatching { reopened.undo() }.isFailure)
        afterSave = {}
        session().undo()
        assertEquals(2, calls)
        assertEquals(0, s.receipt().count)
        assertEquals("Undo must schedule the committed tombstone.", 2, notified)
    }
}
