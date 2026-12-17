package app.stikling.core.storage

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RawRecordStoreTest {
    private val firstId = "550e8400-e29b-41d4-a716-446655440000"
    private val secondId = "550e8400-e29b-41d4-a716-446655440001"
    private val here = RecordSpace(RecordOwner.Collection, "local")
    private val other = RecordSpace(RecordOwner.Collection, "elsewhere")
    private val person = RecordSpace(RecordOwner.Person, "local")
    private val port = MemoryTransactions()
    private val store = RawRecordStore(port)

    private fun record(space: RecordSpace, kind: String = "plants", id: String = firstId, extra: String = "") =
        RawRecord.read(space, kind, """{"id":"$id","future":{"keep":true}$extra}""")

    @Test
    fun keepsCollectionsPeopleAndKindsSeparate() = runBlocking {
        val records = listOf(
            record(here),
            record(here, kind = "Plants"),
            record(here, kind = "newKind"),
            record(other),
            record(person),
            record(person, kind = "settings"),
        )
        store.putAll(records)
        assertSame(records[0], store.find(records[0].key))
        assertEquals(listOf(records[0]), store.list(here, "plants"))
        assertEquals(listOf(records[1]), store.list(here, "Plants"))
        assertEquals(listOf(records[2]), store.list(here, "newKind"))
        assertEquals(listOf(records[3]), store.list(other, "plants"))
        assertEquals(listOf(records[4]), store.list(person, "plants"))
        assertEquals(listOf(records[5]), store.list(person, "settings"))
    }

    @Test
    fun tombstonesRemainReadableAndAreNotSilentlyFiltered() = runBlocking {
        val deleted = record(here, id = secondId, extra = ""","deletedAt":"2026-03-16T18:24:09Z"""")
        val kept = record(here)
        store.putAll(listOf(deleted, kept))

        assertEquals(listOf(kept, deleted), store.list(here, "plants"))
        assertEquals(deleted.json, store.find(deleted.key)?.json)
    }

    @Test
    fun rollbackOnAnInvalidEditKeepsTheOriginalAndMakesNoWrite() = runBlocking {
        val original = record(here)
        store.put(original)
        assertFailsWith<IllegalArgumentException> {
            store.edit(
                original.key,
                listOf(
                    JsonEdit.Set(listOf(JsonStep.Field("nickname")), JsonPrimitive("New")),
                    JsonEdit.Set(listOf(JsonStep.Field("unknownParent"), JsonStep.Field("child")), JsonPrimitive("new")),
                ),
            )
        }

        assertSame(original, store.find(original.key))
        assertEquals(1, port.committedPuts)
        assertNull(store.edit(record(here, id = secondId).key, emptyList()))
        assertSame(original, store.edit(original.key, listOf(JsonEdit.Remove(listOf(JsonStep.Field("absent"))))))
        assertEquals(1, port.committedPuts)
    }

    @Test
    fun putAllRollsBackWhenTheInputFailsPartwayThrough() = runBlocking {
        val before = record(here)
        store.put(before)
        val changed = record(here, extra = ""","nickname":"replacement"""")
        val inputs = sequence {
            yield(changed)
            throw IllegalStateException("Synthetic failure")
        }.asIterable()

        assertFailsWith<IllegalStateException> { store.putAll(inputs) }

        assertSame(before, store.find(before.key))
        assertEquals(1, port.committedPuts)
    }

    @Test
    fun independentEditsBothUseTheLatestStoredSnapshot() = runBlocking {
        val original = record(here)
        store.put(original)
        val first = async {
            store.edit(original.key, listOf(JsonEdit.Set(listOf(JsonStep.Field("nickname")), JsonPrimitive("Fern"))))
        }
        val second = async {
            store.edit(
                original.key,
                listOf(JsonEdit.Set(listOf(JsonStep.Field("future"), JsonStep.Field("count")), JsonPrimitive(2))),
            )
        }
        assertTrue(listOf(first, second).awaitAll().all { it != null })
        val final = store.find(original.key)!!.data

        assertEquals(JsonPrimitive("Fern"), final["nickname"])
        assertEquals(JsonPrimitive(true), final["future"]?.jsonObject?.get("keep"))
        assertEquals(JsonPrimitive(2), final["future"]?.jsonObject?.get("count"))
        assertEquals(3, port.committedPuts)
    }

    /** Test double of the transaction contract; no Android runtime or production data. */
    private class MemoryTransactions : RecordTransactions {
        private val mutex = Mutex()
        private var records = linkedMapOf<RecordKey, RawRecord>()
        var committedPuts = 0
            private set

        override suspend fun <T> read(action: RecordReader.() -> T): T = mutex.withLock {
            MemoryView(records).action()
        }

        override suspend fun <T> write(action: RecordWriter.() -> T): T = mutex.withLock {
            val working = MemoryView(LinkedHashMap(records))
            val result = working.action()
            records = working.records
            committedPuts += working.puts
            result
        }
    }

    private class MemoryView(val records: LinkedHashMap<RecordKey, RawRecord>) : RecordWriter {
        var puts = 0
            private set

        override fun find(key: RecordKey) = records[key]

        override fun list(space: RecordSpace, kind: String): List<RawRecord> =
            records.values.filter { it.key.space == space && it.key.kind == kind }.sortedBy { it.key.id }

        override fun put(record: RawRecord) {
            records[record.key] = record
            puts++
        }
    }
}
