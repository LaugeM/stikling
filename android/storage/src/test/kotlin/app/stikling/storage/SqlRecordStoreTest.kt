package app.stikling.storage

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.SignInStore
import app.stikling.storage.contract.RecordStoreContract
import app.stikling.storage.db.RecordDatabase
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone

class SqlRecordStoreTest : RecordStoreContract() {

    private val drivers = mutableListOf<JdbcSqliteDriver>()

    override fun newStore(): SignInStore {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        RecordDatabase.Schema.create(driver)
        drivers += driver
        return SqlRecordStore(RecordDatabase(driver), Dispatchers.IO)
    }

    private fun plant(space: RecordSpace, n: Int): RawRecord {
        val id = "550e8400-e29b-41d4-a716-" + n.toString().padStart(12, '0')
        return RawRecord.read(space, "plants", """{"id":"$id","future":$n}""")
    }

    @Test
    fun aSqliteFailureInTheSecondBatchRollsBackTheWholeMove() = runBlocking {
        val store = newStore()
        val source = MainSpaces.collection
        val target = RecordSpace(RecordOwner.Collection, "home")
        val kinds = setOf("plants")
        val records = (1..251).map { plant(source, it) }
        store.saveLocal(records)
        val before = store.pending(source, kinds, records.size, null)
        val last = records.last()
        // The 251st record is in the second batch. SQLite refuses to write its copy.
        drivers.single().execute(
            null,
            "CREATE TRIGGER refuse BEFORE INSERT ON raw_record WHEN NEW.space_id = 'home' AND NEW.record_id = '${last.key.id}' " +
                "BEGIN SELECT RAISE(ABORT, 'refused'); END",
            0,
        )

        assertFails { store.moveSignedOut(source, target, TimeZone.UTC) }
        assertTrue(store.list(target, "plants").isEmpty())
        assertTrue(store.pending(target, kinds, records.size, null).isEmpty())
        assertEquals(before, store.pending(source, kinds, records.size, null))
        assertEquals(records.map { it.json }, store.list(source, "plants").map { it.json })
        drivers.single().execute(null, "DROP TRIGGER refuse", 0)
        assertEquals(0, store.moveSignedOut(source, target, TimeZone.UTC))
        assertEquals(records.map { it.json }, store.list(target, "plants").map { it.json })
    }

    @Test
    fun anUnreadableRowStaysWhileEveryOtherRowMoves() = runBlocking {
        val store = newStore()
        val source = MainSpaces.collection
        val target = RecordSpace(RecordOwner.Collection, "home")
        val records = (1..300).map { plant(source, it) }
        store.saveLocal(records)
        val queries = RecordDatabase(drivers.single()).rawRecordsQueries
        for (bad in listOf(records[0], records[260])) {
            queries.putRaw("collection", source.id, "plants", bad.key.id, "unreadable")
        }

        assertEquals(2, store.moveSignedOut(source, target, TimeZone.UTC))
        assertEquals(298, store.list(target, "plants").size)
        assertEquals(298, store.pending(target, setOf("plants"), 400, null).size)
        queries.putRaw("collection", source.id, "plants", records[0].key.id, records[0].json)
        queries.putRaw("collection", source.id, "plants", records[260].key.id, records[260].json)
        assertEquals(0, store.moveSignedOut(source, target, TimeZone.UTC))
        assertEquals(300, store.list(target, "plants").size)
    }

    @AfterTest
    fun closeDrivers() {
        drivers.forEach { it.close() }
        drivers.clear()
    }
}
