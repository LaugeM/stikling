package app.stikling.storage

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.SignInStore
import app.stikling.core.storage.signedInCollection
import app.stikling.core.sync.CollectionDirectory
import app.stikling.storage.contract.RecordStoreContract
import app.stikling.storage.db.RecordDatabase
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
    fun anEmptyCollectionOrChangedPersonalSettingsCannotSlipPastTheSafetyCheck() = runBlocking {
        val store = newStore() as SqlRecordStore
        val space = MainSpaces.collection
        val incoming = plant(space, 1)
        val empty = store.forRestore(space, MainSpaces.person)
        store.saveLocal(listOf(plant(space, 2)))
        assertFailsWith<RestoreSourceChanged> { empty.saveRestore(listOf(incoming), mapOf(incoming.key to null)) {} }

        val beforeSettings = store.forRestore(space, MainSpaces.person)
        store.saveLocal(listOf(RawRecord.read(MainSpaces.person, "settings", incoming.json)))
        assertFailsWith<RestoreSourceChanged> { beforeSettings.saveRestore(listOf(incoming), mapOf(incoming.key to null)) {} }
        assertEquals(listOf(plant(space, 2)), store.list(space, "plants"))

        val retry = store.forRestore(space, MainSpaces.person)
        store.saveLocal(listOf(plant(RecordSpace(RecordOwner.Collection, "another"), 3)))
        retry.saveRestore(listOf(incoming), mapOf(incoming.key to null)) {}
        assertEquals(incoming, store.find(incoming.key))
    }

    @Test
    fun aChangedOriginalInTheSecondRestoreBatchRollsBackTheFirst() = runBlocking {
        val store = newStore()
        val space = MainSpaces.collection
        val rows = (1..501).map { plant(space, it) }
        val originals = rows.associate { it.key to null }
        store.saveLocal(listOf(rows.last()))
        assertFails { store.saveRestore(rows, originals) {} }
        assertEquals(listOf(rows.last()), store.list(space, "plants"))
        assertEquals(listOf(rows.last().key), store.pending(space, setOf("plants"), 501, null).map { it.key })
        store.saveRestore(rows, originals + (rows.last().key to rows.last())) {}
        assertEquals(rows, store.list(space, "plants"))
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
            queries.putRaw("collection", source.id, "plants", bad.key.id, "unreadable", null)
        }

        assertEquals(2, store.moveSignedOut(source, target, TimeZone.UTC))
        assertEquals(298, store.list(target, "plants").size)
        assertEquals(298, store.pending(target, setOf("plants"), 400, null).size)
        queries.putRaw("collection", source.id, "plants", records[0].key.id, records[0].json, null)
        queries.putRaw("collection", source.id, "plants", records[260].key.id, records[260].json, null)
        assertEquals(0, store.moveSignedOut(source, target, TimeZone.UTC))
        assertEquals(300, store.list(target, "plants").size)
    }

    @AfterTest
    fun closeDrivers() {
        drivers.forEach { it.close() }
        drivers.clear()
    }

    @Test
    fun anUnreadableWaitingRecordStopsARemovalAndASqliteFailureRollsItBack() = runBlocking {
        val store = newStore()
        val home = signedInCollection("sam", "home")
        val work = signedInCollection("sam", "work")
        val kinds = setOf("plants")
        for (space in listOf(home, work)) {
            store.saveLocal(listOf(plant(space, 1), plant(space, 2)))
            store.markSent(store.pending(space, kinds, 10, null))
        }
        store.saveDirectory(CollectionDirectory("sam", emptyList()))
        val driver = drivers.single()
        val row = "WHERE space_id = '${work.id}' AND record_id = '${plant(work, 2).key.id}'"
        driver.execute(null, "INSERT INTO record_change SELECT owner_key, space_id, kind, record_id, 'x' FROM raw_record $row", 0)
        driver.execute(null, "UPDATE raw_record SET body = '{' $row", 0)
        val unreadable = store.onlyHere(work)
        assertEquals(1, unreadable.unreadable.size)
        assertEquals(unreadable.unreadable, unreadable.records)
        assertFalse(store.removePerson("sam", emptySet()))
        assertEquals(2, store.list(home, "plants").size)
        driver.execute(null, "DELETE FROM record_change", 0)

        // The last statement of the transaction is refused, as when the process stops before it.
        driver.execute(
            null,
            "CREATE TRIGGER refuse BEFORE DELETE ON collection_directory BEGIN SELECT RAISE(ABORT, 'refused'); END", 0,
        )
        assertFails { store.removePerson("sam", emptySet()) }
        assertEquals(2, store.list(home, "plants").size)
        assertEquals(setOf(home, work), store.recordSpaces())
        assertTrue(store.removals().isEmpty())
        driver.execute(null, "DROP TRIGGER refuse", 0)
        assertTrue(store.removePerson("sam", emptySet()))
        assertTrue(store.recordSpaces().isEmpty())
    }
}
