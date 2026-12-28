package app.stikling.wishes

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val space = MainSpaces.collection

private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

private fun record(kind: String, json: String) = RawRecord.read(space, kind, json)

private fun wish(n: Int, json: String) = record("wishes", """{"id":"${id(n)}",$json}""")

/** Counts the writes, and can fail them. */
private class GatedStore(private val inner: MemoryRecordStore) : RecordStore by inner {
    val saves = AtomicInteger()
    var fails = false

    override suspend fun saveLocal(records: List<RawRecord>) {
        saves.incrementAndGet()
        if (fails) error("The database failed")
        inner.saveLocal(records)
    }
}

class WishSessionTest {
    private val memory = MemoryRecordStore()
    private val store = GatedStore(memory)
    private var current = true
    private var sent = 0

    private fun session(role: CollectionRole = CollectionRole.Editor, login: Login? = null) =
        WishSession(
            store,
            ActiveRecords(login = login, role = role),
            Clock.System,
            TimeZone.UTC,
            isCurrent = { current },
            saved = { sent++ },
        )

    private fun wishes(): List<JsonObject> = runBlocking { memory.list(space, "wishes") }.map { it.data }

    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    @Test
    fun putBackRemovesTheDateAndTheLinkAndKeepsUnknownFields() {
        runBlocking {
            memory.saveLocal(listOf(
                wish(1, """"genus":"Monstera","gotOn":"2024-01-15","plantId":"${id(11)}","isGot":true,"future":"stays""""),
            ))
        }
        runBlocking { session().putBack(id(1)) }

        val saved = wishes().single()
        assertEquals(JsonNull, saved["gotOn"])
        assertEquals(JsonNull, saved["plantId"])
        assertEquals("false", saved.text("isGot"))
        assertEquals("stays", saved.text("future"))
        assertNotEquals(null, saved.text("updatedAt"))
        assertEquals(1, sent)
    }

    @Test
    fun putBackClearsThePropagationLinkToo() {
        runBlocking {
            memory.saveLocal(listOf(
                wish(1, """"name":"Pink syngonium","gotOn":"2024-01-15","propagationId":"${id(12)}","isGot":true"""),
            ))
        }
        runBlocking { session().putBack(id(1)) }

        val saved = wishes().single()
        assertEquals(JsonNull, saved["gotOn"])
        assertEquals(JsonNull, saved["propagationId"])
        assertEquals("false", saved.text("isGot"))
    }

    @Test
    fun aViewerCannotPutBack() {
        runBlocking {
            memory.saveLocal(listOf(
                wish(1, """"genus":"Monstera","gotOn":"2024-01-15","isGot":true"""),
            ))
        }
        val refused = runCatching {
            runBlocking {
                session(role = CollectionRole.Viewer, login = Login("synthetic")).putBack(id(1))
            }
        }

        assertTrue(refused.isFailure)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
        assertEquals("2024-01-15", wishes().single().text("gotOn"))
    }

    @Test
    fun nothingIsSavedWhenTheCollectionWasSwitched() {
        runBlocking {
            memory.saveLocal(listOf(
                wish(1, """"genus":"Monstera","gotOn":"2024-01-15","isGot":true"""),
            ))
        }
        current = false
        val refused = runCatching {
            runBlocking { session().putBack(id(1)) }
        }

        assertTrue(refused.isFailure)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
        assertEquals("2024-01-15", wishes().single().text("gotOn"))
    }

    @Test
    fun anOpenWishGivesNoWrites() {
        runBlocking {
            memory.saveLocal(listOf(
                wish(1, """"genus":"Monstera","isGot":false"""),
            ))
        }
        runBlocking { session().putBack(id(1)) }

        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
    }

    @Test
    fun aWishIsPutOnAnOrderAndIsNotMarkedGot() {
        runBlocking {
            memory.saveLocal(listOf(
                wish(1, """"genus":"Monstera","isGot":false"""),
                record("orders", """{"id":"${id(2)}","sellerName":"Leaf shop","orderedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00Z"}"""),
            ))
        }
        val onOrder = runBlocking { session().addToOrder(id(1), id(2)) }

        assertTrue(onOrder)
        val items = runBlocking { memory.list(space, "orderItems") }
        assertEquals(1, items.size)
        assertEquals(id(2), items.single().data.text("orderId"))
        assertEquals(id(1), items.single().data.text("wishId"))
        assertEquals("Monstera", items.single().data.text("genus"))
        // The wish is not marked got, which waits for the unpacking
        assertNull(wishes().single().text("gotOn"))
        assertEquals(1, store.saves.get())
        assertEquals(1, sent)
    }

    @Test
    fun aWishIsNotPutOnTheSameOrderTwice() {
        runBlocking {
            memory.saveLocal(listOf(
                wish(1, """"genus":"Monstera","isGot":false"""),
                record("orders", """{"id":"${id(2)}","sellerName":"Leaf shop","orderedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00Z"}"""),
            ))
        }
        assertTrue(runBlocking { session().addToOrder(id(1), id(2)) })
        // The second call reads the records again and finds the item the first one made
        assertTrue(runBlocking { session().addToOrder(id(1), id(2)) })

        assertEquals(1, runBlocking { memory.list(space, "orderItems") }.size)
        assertEquals(1, store.saves.get())
        assertEquals(1, sent)
    }

    @Test
    fun aViewerCannotPutAWishOnAnOrder() {
        runBlocking {
            memory.saveLocal(listOf(
                wish(1, """"genus":"Monstera","isGot":false"""),
                record("orders", """{"id":"${id(2)}","sellerName":"Leaf shop","orderedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00Z"}"""),
            ))
        }
        val refused = runCatching {
            runBlocking {
                session(role = CollectionRole.Viewer, login = Login("synthetic")).addToOrder(id(1), id(2))
            }
        }

        assertTrue(refused.isFailure)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
        assertEquals(0, runBlocking { memory.list(space, "orderItems") }.size)
    }

    @Test
    fun nothingIsSavedForAnOrderWhenTheCollectionWasSwitched() {
        runBlocking {
            memory.saveLocal(listOf(
                wish(1, """"genus":"Monstera","isGot":false"""),
                record("orders", """{"id":"${id(2)}","sellerName":"Leaf shop","orderedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00Z"}"""),
            ))
        }
        current = false
        val refused = runCatching {
            runBlocking { session().addToOrder(id(1), id(2)) }
        }

        assertTrue(refused.isFailure)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
        assertEquals(0, runBlocking { memory.list(space, "orderItems") }.size)
    }

    @Test
    fun anOrderThatIsNotThereGivesNoWrites() {
        runBlocking {
            memory.saveLocal(listOf(
                wish(1, """"genus":"Monstera","isGot":false"""),
            ))
        }
        val onOrder = runBlocking { session().addToOrder(id(1), id(2)) }

        assertFalse(onOrder)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
    }
}
