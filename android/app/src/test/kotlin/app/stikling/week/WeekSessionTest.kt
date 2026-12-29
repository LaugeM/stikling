package app.stikling.week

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
