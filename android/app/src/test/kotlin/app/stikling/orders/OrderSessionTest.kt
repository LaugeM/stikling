package app.stikling.orders

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditQuestion
import app.stikling.core.orders.OrderPageRules
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderSessionTest {
    private val memory = MemoryRecordStore()
    private var fails = false
    private var current = true
    private val store = object : RecordStore by memory {
        override suspend fun saveLocal(records: List<RawRecord>) = if (fails) error("The database failed") else memory.saveLocal(records)
    }
    private val clock = object : Clock { override fun now(): Instant = TodayRecords.now }
    private var sent = 0

    private fun session(role: CollectionRole? = null, zone: () -> TimeZone = { TimeZone.UTC }) =
        OrderSession(store, ActiveRecords(login = role?.let { Login("synthetic") }, role = role),
            clock, zone, "en", { current }, { sent++ })

    private suspend fun rows(kind: String) = memory.list(MainSpaces.collection, kind)

    private suspend fun parcel() {
        store.put("orders", """{"id":"${id(1)}","sellerName":"Leaf","orderedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00Z"}""")
        store.put("orderItems", """{"id":"${id(2)}","orderId":"${id(1)}","name":"Fern","createdAt":"2026-12-01T00:00:00Z"}""",
            """{"id":"${id(3)}","orderId":"${id(1)}","genus":"Hoya","price":20,"createdAt":"2026-12-02T00:00:00Z"}""")
    }

    private suspend fun choices() = OrderPageRules.startingChoices(session().load().parcel(id(1))!!)

    @Test
    fun aBoxUnpackedTwiceMakesEachPlantOnce() = runBlocking<Unit> {
        parcel()
        val choices = choices()
        val skipped = List(2) { async { session().unpack(id(1), choices, TodayRecords.today, "Kitchen") } }.awaitAll()
        assertEquals(listOf(0, 2), skipped.sorted())
        assertEquals(2, rows("plants").size)
        assertEquals(1, rows("places").size)
        assertEquals(1, sent)
    }

    @Test
    fun anUnpackingThatFailsLeavesNothingBehind() = runBlocking<Unit> {
        parcel()
        val choices = choices()
        fails = true
        assertTrue(runCatching { session().unpack(id(1), choices, TodayRecords.today, "Kitchen") }.isFailure)
        fails = false
        current = false
        assertTrue(runCatching { session().unpack(id(1), choices, TodayRecords.today, "Kitchen") }.isFailure)
        assertTrue(rows("plants").isEmpty() && rows("places").isEmpty())
        assertEquals(0, sent)
        assertEquals(2, choices().size)
    }

    @Test
    fun aDeletedOrderCannotBeUnpackedAndItsPlantsStay() = runBlocking<Unit> {
        parcel()
        val choices = choices()
        session().unpack(id(1), choices.take(1), TodayRecords.today, null)
        session().delete(id(1))
        assertTrue(runCatching { session().unpack(id(1), choices.drop(1), TodayRecords.today, null) }.exceptionOrNull() is OrderGoneException)
        assertEquals(null, session().load().parcel(id(1)))
        assertEquals(1, session().load().plantChoices.size)
    }

    @Test
    fun aHelperAndAViewerCannotChangeAnOrder() = runBlocking<Unit> {
        parcel()
        val choices = choices()
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertTrue(!session(role).load().canEdit)
            assertTrue(runCatching { session(role).delete(id(1)) }.isFailure)
            assertTrue(runCatching { session(role).unpack(id(1), choices, TodayRecords.today, null) }.isFailure)
        }
        assertEquals(0, sent)
    }

    @Test
    fun aZoneChangeIsReadByTheNextWrite() = runBlocking<Unit> {
        parcel()
        var zone: TimeZone = TimeZone.UTC
        val changing = session(zone = { zone })
        val choices = choices().map { it.copy(cutting = true) }
        changing.unpack(id(1), choices.take(1), TodayRecords.today, null)
        zone = TimeZone.of("+14:00")
        changing.unpack(id(1), choices.drop(1), TodayRecords.today, null)

        val occurred = rows("timeline").map { it.data.getValue("occurredAt").jsonPrimitive.content }
        assertTrue(occurred.any { it.endsWith("+00:00") })
        assertTrue(occurred.any { it.endsWith("+14:00") })
    }

    @Test
    fun anOrderDeletedWhileItsFormWasOpenStaysDeleted() = runBlocking<Unit> {
        parcel()
        val draft = OrderPageRules.form(session().load(), TodayRecords.today, id(1), { id(9) })!!
        store.put("orders", """{"id":"${id(1)}","updatedAt":"2026-12-10T00:00:00Z","deletedAt":"2026-12-10T00:00:00Z"}""")

        val typed = draft.copy(draft = draft.draft.copy(notes = "Typed"))
        assertEquals(EditQuestion.Deleted, (runCatching { session().save(typed) }.exceptionOrNull() as AskFirst).question)

        assertTrue(rows("orders").single().data["deletedAt"]!!.jsonPrimitive.isString)
        assertEquals(0, sent)

        session().save(typed, EditAnswers(bringBack = true))
        val back = session().load().parcel(id(1))!!
        assertEquals("Typed", back.notes)
        assertEquals("Leaf", back.sellerName)
        assertEquals(2, back.lines.size)
    }
}
