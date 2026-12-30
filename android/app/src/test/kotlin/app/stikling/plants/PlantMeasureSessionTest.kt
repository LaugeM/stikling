package app.stikling.plants

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.Mentions
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.record
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Measuring from the plant page, against the in-memory store. */
class PlantMeasureSessionTest {
    private val store = MemoryRecordStore()
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }
    private var made = 0
    private val fern = """{"id":"${id(1)}","nickname":"Fern"}"""
    private val tall = MeasureDraft(typed = mapOf("Height" to "12.5"))

    private suspend fun page(over: RecordStore = store, active: ActiveRecords = ActiveRecords()) = PlantPageSession(
        over, clock, TimeZone.UTC, "en", id(1), active, isCurrent = { true }, saved = {}, newId = { id(9000 + ++made) },
    ).also { it.load() }

    private suspend fun rows(kind: String, space: RecordSpace = MainSpaces.collection) = store.list(space, kind).map { it.data }
    private suspend fun values() = rows("measurements").filter { (it["deletedAt"] ?: JsonNull) == JsonNull }
        .associate { it.text("kind") to it.text("value") }
    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

    @Test
    fun aNoteAndItsMeasurementsAreSavedTogether() = runBlocking {
        store.put("plants", fern)
        val page = page()

        assertTrue(page.addNote("A new leaf.", day(0), tall))

        val entry = rows("timeline").single()
        assertEquals("Note", entry.text("kind"))
        assertEquals("A new leaf.", entry.text("text"))
        assertEquals(entry.text("id"), rows("measurements").single().text("entryId"))
        assertEquals(mapOf("Height" to "12.5"), values())
        assertEquals(JustSaved.Note, page.state.saved)
    }

    @Test
    fun measurementsAloneAreAnEntryOfTheirOwn() = runBlocking {
        store.put("plants", fern)
        val page = page()

        assertTrue(page.addNote("", day(-2), tall))

        val entry = rows("timeline").single()
        assertEquals("Change", entry.text("kind"))
        assertEquals("Measured", entry.text("event"))
        assertEquals("Measured: 12.5 cm tall", entry.text("text"))
        assertEquals(JustSaved.Measured, page.state.saved)
    }

    @Test
    fun aWrongNumberSavesNothing() = runBlocking {
        store.put("plants", fern)
        val page = page()

        assertFalse(page.addNote("A new leaf.", day(0), MeasureDraft(typed = mapOf("Leaves" to "2.5"))))

        assertEquals(SaveProblem.Refused, page.state.problem)
        assertTrue(rows("timeline").isEmpty())
        assertTrue(rows("measurements").isEmpty())
    }

    @Test
    fun aFailedSaveLeavesNothingBehindAndTheSecondTrySavesOnce() = runBlocking {
        store.put("plants", fern)
        var broken = true
        val failing = object : RecordStore by store {
            override suspend fun saveLocal(records: List<RawRecord>) =
                if (broken) throw IOException("full") else store.saveLocal(records)
        }
        val page = page(failing)

        assertFalse(page.addNote("Once", day(0), tall))
        assertEquals(SaveProblem.Failed, page.state.problem)
        assertTrue(rows("timeline").isEmpty())
        assertTrue(rows("measurements").isEmpty())
        broken = false
        assertTrue(page.addNote("Once", day(0), tall))

        assertEquals(1, rows("timeline").size)
        assertEquals(1, rows("measurements").size)
    }

    @Test
    fun aSaveWhoseAnswerWasLostIsNotMadeTwice() = runBlocking {
        for ((number, text) in listOf("A note." to tall, "" to tall, "Only words." to MeasureDraft()).withIndex()) {
            val (words, draft) = text
            val kept = MemoryRecordStore()
            kept.put("plants", fern)
            val entry = id(700 + number)
            assertTrue(page(kept).addNote(words, day(0), draft, entry))
            // The app was stopped before it heard, and the sheet is restored with the same id
            assertTrue(page(kept).addNote(words, day(0), draft, entry))

            assertEquals(1, kept.list(MainSpaces.collection, "timeline").size)
            assertEquals(if (draft.hasInput) 1 else 0, kept.list(MainSpaces.collection, "measurements").size)
        }
    }

    @Test
    fun whatWasChangedAfterALostAnswerIsAnEntryOfItsOwn() = runBlocking {
        store.put("plants", fern)
        val page = page()
        assertTrue(page.addNote("A note.", day(0), tall, id(700)))
        val other = MeasureDraft(typed = mapOf("Height" to "13"))

        assertTrue(page.addNote("A note.", day(0), other, id(700)))
        assertTrue(page.addNote("A note.", day(0), other, id(700)))

        assertEquals(2, rows("timeline").size)
        assertEquals(2, rows("measurements").size)
    }

    @Test
    fun aNoteDeletedAfterALostAnswerStaysDeletedButAChangedOneIsSaved() = runBlocking {
        val other = MeasureDraft(typed = mapOf("Height" to "13"))
        for ((number, text) in listOf("A note." to tall, "" to tall, "Only words." to MeasureDraft()).withIndex()) {
            val (words, draft) = text
            val kept = MemoryRecordStore()
            kept.put("plants", fern)
            val entry = id(700 + number)
            assertTrue(page(kept).addNote(words, day(0), draft, entry))
            for (kind in listOf("timeline", "measurements")) for (row in kept.list(MainSpaces.collection, kind)) {
                kept.put(kind, JsonObject(row.data + ("deletedAt" to JsonPrimitive("2026-12-17T08:00:00Z"))).toString())
            }
            suspend fun live(kind: String) = kept.list(MainSpaces.collection, kind).map { it.data }
                .filter { (it["deletedAt"] ?: JsonNull) == JsonNull }

            assertTrue(page(kept).addNote(words, day(0), draft, entry))
            assertTrue(live("timeline").isEmpty())
            assertTrue(live("measurements").isEmpty())

            repeat(2) { assertTrue(page(kept).addNote(words, day(0), other, entry)) }
            assertEquals(live("timeline").single().text("id"), live("measurements").single().text("entryId"))
            assertEquals("13", live("measurements").single().text("value"))
        }
    }

    @Test
    fun retryingIdenticalWordsKeepsDistinctTargetsAndNeverDuplicatesEitherWrite() = runBlocking {
        store.put("plants", fern)
        val entry = id(700)
        fun picked(n: Int, extra: Int = 0) = listOf(buildJsonObject {
            put("id", id(n)); put("kind", "Plant"); put("name", "Moss"); put("extra", extra)
        })
        // Re-opening the real note session simulates losing the first response before the sheet closes.
        for (n in listOf(2, 3, 3, 4, 4)) assertTrue(page().addNote("@Moss", day(0), id = entry, picked = picked(n)))
        assertTrue(page().addNote("@Moss", day(0), id = entry, picked = picked(3, extra = 1)))
        assertEquals(listOf(id(2), id(3), id(4)),
            rows("timeline").map { Mentions.stored(it).single().text("id") }.sortedBy { it })
    }

    @Test
    fun aPlantDeletedUnderAnotherSpellingGetsNothing() = runBlocking {
        store.put("plants", fern)
        val page = page()
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","DeletedAt":"2026-12-17T08:00:00Z"}""")

        assertFalse(page.addNote("Text", day(0), tall))

        assertTrue(rows("timeline").isEmpty())
    }

    @Test
    fun aSecondTapWhileTheFirstIsSavedMakesOneEntry() = runBlocking {
        store.put("plants", fern)
        val gate = CompletableDeferred<Unit>()
        val slow = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T {
                gate.await()
                return store.withPullLock(block)
            }
        }
        val page = page(slow)

        val first = async { page.addNote("", day(0), tall) }
        while (!page.state.busy) yield()
        assertFalse(page.addNote("", day(0), tall))
        gate.complete(Unit)

        assertTrue(first.await())
        assertEquals(1, rows("timeline").size)
        assertEquals(1, rows("measurements").size)
    }

    @Test
    fun aCorrectionAddsChangesAndRemovesMeasurements() = runBlocking {
        store.put("plants", fern)
        val page = page()
        assertTrue(page.addNote("Before", day(0), tall))
        val entry = rows("timeline").single().text("id")!!

        val draft = MeasureDraft(typed = mapOf("Height" to "14", "Leaves" to "7"))
        assertTrue(page.correctNote(entry, draft) { note, on -> note.text to on })
        assertEquals(mapOf("Height" to "14", "Leaves" to "7"), values())

        assertTrue(page.correctNote(entry, MeasureDraft(typed = mapOf("Height" to ""))) { note, on -> note.text to on })
        assertEquals(mapOf("Leaves" to "7"), values())

        // Emptied of its text, it stays as an entry of what was measured
        assertTrue(page.correctNote(entry) { _, on -> "" to on })
        assertEquals("Measured", rows("timeline").single().text("event"))
        assertEquals(mapOf("Leaves" to "7"), values())
    }

    @Test
    fun aPlantDeletedElsewhereGetsNothing() = runBlocking {
        store.put("plants", fern)
        val page = page()
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","deletedAt":"2026-12-17T08:00:00Z"}""")

        assertFalse(page.addNote("", day(0), tall))

        assertTrue(rows("timeline").isEmpty())
        assertTrue(rows("measurements").isEmpty())
    }

    @Test
    fun aHelperAndAViewerMeasureNothing() = runBlocking {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val active = ActiveRecords(Login(null), id(98), id(90 + role.ordinal), role)
            store.saveLocal(listOf(record("plants", fern, active.space)))
            val page = page(active = active)

            assertFalse(page.addNote("Text", day(0), tall))

            assertTrue(rows("timeline", active.space).isEmpty())
            assertTrue(rows("measurements", active.space).isEmpty())
        }
    }
}
