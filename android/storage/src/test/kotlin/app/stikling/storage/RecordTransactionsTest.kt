package app.stikling.storage

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.storage.db.RecordDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

class RecordTransactionsTest {
    private val space = RecordSpace(RecordOwner.Collection, "local")

    private fun record(id: String, extra: String = "") =
        RawRecord.read(space, "plants", """{"id":"$id"$extra}""")

    @Test
    fun aDirectoryIgnoresNewFieldsAndAnUnreadableOneIsTreatedAsMissing() = runBlocking {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            RecordDatabase.Schema.create(driver)
            val database = RecordDatabase(driver)
            val store = SqlRecordStore(database, Dispatchers.IO)
            val membership = """{"id":"home","name":"Home","role":"Editor","extra":1}"""
            val queries = database.rawRecordsQueries
            queries.putDirectory("me", """{"personId":"me","collections":[$membership],"future":true}""")
            assertEquals("home", store.directory("me")?.collections?.single()?.id)
            queries.putDirectory("me", "{")
            assertNull(store.directory("me"))
        }
    }

    @Test
    fun aMalformedPendingBodyIsDistinctFromAMissingRecordAndDoesNotBlockLaterRows() = runBlocking {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            RecordDatabase.Schema.create(driver)
            val database = RecordDatabase(driver)
            val store = SqlRecordStore(database, Dispatchers.IO)
            val broken = record("550e8400-e29b-41d4-a716-446655440000")
            val valid = record("550e8400-e29b-41d4-a716-446655440001")
            store.saveLocal(listOf(broken, valid))
            database.rawRecordsQueries.putRaw("collection", space.id, "plants", broken.key.id, "{", null)

            val pending = store.pending(space, setOf("plants"), 10, null)
            assertEquals(broken.key, pending.first().key)
            assertTrue(pending.first().unreadable)
            assertEquals(valid.json, pending.last().record?.json)
        }
    }

    @Test
    fun aPendingRecordWithAMismatchedBodyDoesNotBlockLaterChanges() = runBlocking {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            RecordDatabase.Schema.create(driver)
            val database = RecordDatabase(driver)
            val store = SqlRecordStore(database, Dispatchers.IO)
            val broken = record("550e8400-e29b-41d4-a716-446655440000")
            val valid = record("550e8400-e29b-41d4-a716-446655440001")
            store.saveLocal(listOf(broken, valid))
            val before = store.pending(space, setOf("plants"), 10, null)
            database.rawRecordsQueries.putRaw("collection", space.id, "plants", broken.key.id, valid.json, null)

            val after = store.pending(space, setOf("plants"), 10, null)
            assertEquals(before.first().copy(record = null, unreadable = true), after.first())
            assertEquals(before.last(), after.last())
        }
    }

    @Test
    fun aFailurePartwayThroughAWriteKeepsNoneOfItsRecordsOrMarks() = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            RecordDatabase.Schema.create(driver)
            val database = RecordDatabase(driver)
            val store = SqlRecordStore(database, Dispatchers.IO)
            val before = record("550e8400-e29b-41d4-a716-446655440000")
            store.saveLocal(listOf(before))
            val markBefore = store.pending(space, setOf("plants"), 10, null).single().mark

            val changed = record(before.key.id, ""","name":"lost"""")
            val added = record("550e8400-e29b-41d4-a716-446655440001")
            assertFailsWith<IllegalStateException> {
                RecordTransactions(database, Dispatchers.IO).write {
                    put(changed)
                    putMark(changed.key, "new mark")
                    put(added)
                    putMark(added.key, "added mark")
                    throw IllegalStateException("Synthetic write failure")
                }
            }

            assertEquals(before.json, store.find(before.key)?.json)
            assertNull(store.find(added.key))
            val pending = store.pending(space, setOf("plants"), 10, null).single()
            assertEquals(before.key, pending.key)
            assertEquals(markBefore, pending.mark)
        } finally {
            driver.close()
        }
    }
}
