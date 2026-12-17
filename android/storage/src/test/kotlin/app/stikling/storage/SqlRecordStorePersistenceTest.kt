package app.stikling.storage

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.core.sync.SyncState
import app.stikling.storage.db.RecordDatabase
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

class SqlRecordStorePersistenceTest {

    private val collection = RecordSpace(RecordOwner.Collection, "local")
    private val secondCollection = RecordSpace(RecordOwner.Collection, "second")
    private val person = RecordSpace(RecordOwner.Person, "local")
    private val id = "550e8400-e29b-41d4-a716-446655440000"

    private fun record(space: RecordSpace, kind: String, extra: String = "") = RawRecord.read(
        space,
        kind,
        """{ "id": "$id", "future": {"data": [null, {"tag": 123456789012345678901234567890}]}$extra }""",
    )

    @Test
    fun recordsAndChangeListEntriesSurviveClosingAndReopening() = runBlocking {
        val folder = Files.createTempDirectory("stikling-sql-record-store-").toFile()
        val url = "jdbc:sqlite:${folder.resolve("records.db").absolutePath}"
        val normal = record(collection, "plants")
        val gone = record(secondCollection, "plants", """, "deletedAt": "2026-03-16T18:24:09Z" """)
        val personal = record(person, "settings", """, "futureLanguage": "something-new" """)
        val unknown = record(collection, "futureKind")
        val all = listOf(normal, gone, personal, unknown)
        val marks = mutableMapOf<RecordKey, String>()
        val state = SyncState(12, "plants,settings")
        val directory = CollectionDirectory(person.id, listOf(Membership(collection.id, "Home", CollectionRole.Editor)))
        try {
            run {
                val driver = JdbcSqliteDriver(url)
                try {
                    RecordDatabase.Schema.create(driver)
                    val store = SqlRecordStore(RecordDatabase(driver), Dispatchers.IO)
                    store.saveSyncState(collection, state)
                    store.saveDirectory(directory)
                    // saveLocal takes one space per call.
                    all.groupBy { it.key.space }.values.forEach { store.saveLocal(it) }
                    for (expect in all) {
                        val entry = store.pending(expect.key.space, setOf(expect.key.kind), 10, null).single()
                        marks[expect.key] = entry.mark
                    }
                } finally {
                    driver.close()
                }
            }
            run {
                val driver = JdbcSqliteDriver(url)
                try {
                    // No schema creation: the file alone must bring the tables back.
                    val store = SqlRecordStore(RecordDatabase(driver), Dispatchers.IO)
                    assertEquals(state, store.syncState(collection))
                    assertEquals(directory, store.directory(person.id))
                    for (expect in all) {
                        assertEquals(expect.json, store.find(expect.key)?.json)
                    }
                    assertEquals(listOf(normal.json), store.list(collection, "plants").map { it.json })
                    assertEquals(listOf(gone.json), store.list(secondCollection, "plants").map { it.json })
                    assertEquals(listOf(personal.json), store.list(person, "settings").map { it.json })
                    assertEquals(listOf(unknown.json), store.list(collection, "futureKind").map { it.json })
                    assertNull(store.find(unknown.key.copy(kind = "FutureKind")))
                    assertEquals(emptyList(), store.list(person, "plants"))
                    for (expect in all) {
                        val entry = store.pending(expect.key.space, setOf(expect.key.kind), 10, null).single()
                        assertEquals(expect.key, entry.key)
                        assertEquals(marks[expect.key], entry.mark)
                        assertEquals(expect.json, entry.record?.json)
                        assertTrue(entry.mark.isNotBlank())
                    }
                } finally {
                    driver.close()
                }
            }
        } finally {
            check(folder.deleteRecursively())
        }
    }
}
