package app.stikling.quickadd

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.names.PlantDictionary
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.imports.ReceiptFile
import app.stikling.moving.TransferSession
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.*
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class QuickBatchTest {
    private val store = MemoryRecordStore()
    private val space = MainSpaces.collection
    private var saved: String? = null
    private val file = object : ReceiptFile {
        override fun load() = saved
        override fun save(text: String) { saved = text }
        override fun clear() { saved = null }
    }
    private val dictionary = PlantDictionary.read("""{"genera":[{"name":"Hoya","species":["carnosa"]}]}""")
    private fun batch(records: RecordStore = store, active: ActiveRecords = ActiveRecords()) =
        QuickBatch(TransferSession(records, active, "en", dictionary, { true }, {}), file)

    @Test fun unreadableDraftStaysUntilDiscardedAndCannotEraseANewerDraft() = runBlocking {
        val batch = batch()
        saved = "{"
        assertTrue(runCatching { batch.restore() }.exceptionOrNull() is kotlinx.serialization.SerializationException)
        assertEquals("{", saved)
        saved = "newer"
        assertTrue(runCatching { batch.discard() }.isFailure)
        assertEquals("newer", saved)
        runCatching { batch.restore() }
        batch.discard()
        assertEquals("", batch.restore().text)
    }

    @Test fun repeatedNamesAndRemovedRowsSurviveReopeningAndTwoTapsCommitOnce() = runBlocking {
        val first = batch()
        val draft = first.restore().copy(text = "hoya Carnosa small; One, One\r\nTwo", room = "Kitchen / Shelf", removed = setOf(3))
        first.edit(draft)
        val next = batch()
        assertEquals(draft, next.restore())
        val rows = next.preview(draft)
        assertEquals(listOf("Hoya carnosa", "One", "One"), rows.map { it.name })
        assertEquals("small", rows.first().notes)
        listOf(first, next).map { async { it.save(draft, rows) } }.awaitAll()
        val plants = store.list(space, "plants")
        assertEquals(3, plants.size)
        assertEquals(3, store.list(space, "timeline").size)
        assertEquals(2, store.list(space, "places").size)
        assertEquals(1, plants.map { it.data.getValue("placeId").jsonPrimitive.content }.distinct().size)
        assertTrue(next.preview(draft).all { it.alreadyHave })
        assertNull(saved)
    }

    @Test fun failureBeforeAndInterruptionAfterCommitAreDistinguishable() = runBlocking {
        var commit = false
        val broken = object : RecordStore by store {
            override suspend fun saveLocal(records: List<RawRecord>) {
                if (commit) store.saveLocal(records)
                error("interrupted")
            }
        }
        val screen = batch(broken)
        val draft = screen.restore().copy(text = "One, Two", room = "Hall")
        screen.edit(draft)
        val rows = screen.preview(draft)
        assertTrue(runCatching { screen.save(draft, rows) }.isFailure)
        assertTrue(store.list(space, "places").isEmpty())
        assertEquals(draft, batch().restore())
        commit = true
        assertTrue(runCatching { screen.save(draft, rows) }.isFailure)
        assertNotNull(saved)
        assertEquals("", batch().restore().text)
        assertNull(saved)
        assertEquals(2, store.list(space, "plants").size)
    }

    @Test fun staleScreensAndNonEditorsCannotWrite() = runBlocking {
        val one = batch()
        val two = batch()
        val draft = one.restore().copy(text = "One")
        two.restore()
        one.edit(draft)
        assertTrue(runCatching { two.edit(draft.copy(text = "Other")) }.isFailure)
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            val denied = batch(active = ActiveRecords(login = Login("test"), role = role))
            assertTrue(runCatching { denied.restore() }.isFailure)
            assertTrue(runCatching { denied.save(draft, one.preview(draft)) }.isFailure)
        }
        assertTrue(store.list(space, "plants").isEmpty())
    }
}
