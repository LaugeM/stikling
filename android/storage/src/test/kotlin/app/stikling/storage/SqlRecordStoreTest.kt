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
import kotlin.test.assertFailsWith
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

    @Test
    fun failureInTheSecondBatchRollsBackTheWholeMove() = runBlocking {
        val store = newStore()
        val source = MainSpaces.collection
        val target = RecordSpace(RecordOwner.Collection, "home")
        val kinds = setOf("plants")
        val records = (1..251).map {
            val id = "550e8400-e29b-41d4-a716-" + it.toString().padStart(12, '0')
            RawRecord.read(source, "plants", """{"id":"$id","future":$it}""")
        }
        store.saveLocal(records)
        val before = store.pending(source, kinds, records.size, null)
        val queries = RecordDatabase(drivers.single()).rawRecordsQueries
        val last = records.last()
        queries.putRaw("collection", source.id, "plants", last.key.id, "unreadable")

        assertFailsWith<IllegalArgumentException> { store.moveSignedOut(target, TimeZone.UTC) }
        assertTrue(store.list(target, "plants").isEmpty())
        assertTrue(store.pending(target, kinds, records.size, null).isEmpty())
        queries.putRaw("collection", source.id, "plants", last.key.id, last.json)
        assertEquals(before, store.pending(source, kinds, records.size, null))
        store.moveSignedOut(target, TimeZone.UTC)
        assertEquals(records.map { it.json }, store.list(target, "plants").map { it.json })
    }

    @AfterTest
    fun closeDrivers() {
        drivers.forEach { it.close() }
        drivers.clear()
    }
}
