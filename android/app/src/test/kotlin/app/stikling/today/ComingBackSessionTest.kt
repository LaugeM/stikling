package app.stikling.today

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.record
import app.stikling.today.TodayRecords.today
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Done and "Again next year" against the in-memory store. */
class ComingBackSessionTest {
    private val store = MemoryRecordStore()
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }
    private var told = 0
    private var current = true
    private val helper = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
    private val viewer = ActiveRecords(Login(null), id(98), id(97), CollectionRole.Viewer)

    private fun session(active: ActiveRecords = ActiveRecords(), records: RecordStore = store) =
        ComingBackSession(records, active, clock, TimeZone.UTC, false, isCurrent = { current }, saved = { told++ })

    private fun note(text: String = "Repot.", by: String = id(98), more: String = "") =
        """{"id":"${id(1)}","subjectType":"Plant","subjectId":"${id(2)}","kind":"Note","text":"$text",
            "occurredAt":"2025-12-17T12:00:00Z","comesBackOn":"$today","createdBy":"$by","future":1$more}"""

    private suspend fun stored(space: RecordSpace = MainSpaces.collection) = store.list(space, "timeline").single().data
    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

    @Test
    fun doneIsSavedOnceOnTheNoteAsItIsStoredNow() = runBlocking {
        store.put("timeline", note())
        // Another device rewrote the text after Today was read
        store.put("timeline", note("Repot in clay."))

        assertFalse(session().answer(id(1), today, again = false))
        assertFalse(session().answer(id(1), today, again = false))
        assertFalse(session().answer(id(1), today, again = true))

        assertEquals(listOf("Repot in clay.", today.toString(), today.toString(), "1"),
            listOf("text", "comesBackOn", "cameBackDoneOn", "future").map { stored().text(it) })
        assertEquals(1, told)
    }

    @Test
    fun againNextYearMovesTheDay() = runBlocking {
        store.put("timeline", note())

        assertFalse(session().answer(id(1), today, again = true))

        assertEquals("2027-12-17", stored().text("comesBackOn"))
        assertNull(stored().text("cameBackDoneOn"))
    }

    @Test
    fun aNoteDeletedSomewhereElseIsSaidToBeGoneAndStaysDeleted() = runBlocking {
        store.put("timeline", note(more = ""","deletedAt":null,"DeletedAt":"2026-12-16T08:00:00Z""""))
        val before = store.list(MainSpaces.collection, "timeline").single().json

        assertTrue(session().answer(id(1), today, again = false))
        assertTrue(session().answer(id(7), today, again = false))

        assertEquals(before, store.list(MainSpaces.collection, "timeline").single().json)
        assertEquals(0, told)
    }

    @Test
    fun aHelperAnswersOnlyTheirOwnAndAViewerNothing() = runBlocking {
        store.saveLocal(listOf(record("timeline", note(by = id(50)), helper.space)))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { session(helper).answer(id(1), today, false) } }
        assertThrows(IllegalStateException::class.java) { runBlocking { session(viewer).answer(id(1), today, false) } }
        assertNull(stored(helper.space).text("cameBackDoneOn"))

        store.saveLocal(listOf(record("timeline", note(by = id(98)), helper.space)))
        assertFalse(session(helper).answer(id(1), today, again = false))
        assertEquals(today.toString(), stored(helper.space).text("cameBackDoneOn"))
    }

    @Test
    fun anAnswerOnItsWayWhenTheCollectionChangedIsNotSaved() = runBlocking {
        store.put("timeline", note())
        val changing = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T {
                current = false
                return store.withPullLock(block)
            }
        }

        assertThrows(IllegalStateException::class.java) {
            runBlocking { session(records = changing).answer(id(1), today, false) }
        }
        assertNull(stored().text("cameBackDoneOn"))
    }
}
