package app.stikling.storage

import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.forSubject
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidRecordStorageTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val json = """{"id":"$id","name":"Monstera","future":{"kept":[1.50,null]}}"""

    @Test
    fun theAppOwnsOneStoreAndOpensItOnce() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as StiklingApplication
        assertSame(app.records, app.records)
        assertSame(app.records.open(), app.records.open())
        app.records.close()
    }

    @Test
    fun aRecordInTheMainCollectionIsReadBackAfterTheFileIsOpenedAgain() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val name = "open-again.db"
        val key = RecordKey(MainSpaces.collection, "plants", id)

        val first = AndroidRecordStorage(context, name)
        first.open().saveLocal(listOf(RawRecord.read(MainSpaces.collection, "plants", json)))
        assertEquals(json, first.open().find(key)?.json)
        first.close()

        val second = AndroidRecordStorage(context, name)
        val store = second.open()
        assertEquals(json, store.find(key)?.json)
        val pending = store.pending(MainSpaces.collection, setOf("plants"), 10, null)
        assertEquals(listOf(key), pending.map { it.key })
        assertTrue(store.list(MainSpaces.person, "settings").isEmpty())
        second.close()
    }

    @Test
    fun openingVersionOneBackfillsSubjectsBeforeTheStoreIsUsed() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val name = "upgrade.db"
        val file = context.getDatabasePath(name)
        val storage = AndroidRecordStorage(context, name)
        val subject = "01ef98bf-d649-4fa8-928d-4c060a3ca624"
        val body = """{"id":"$id","SubjectId":"${subject.uppercase()}"}"""
        try {
            File("../storage/src/main/sqldelight/databases/1.db").copyTo(file, overwrite = true)
            android.database.sqlite.SQLiteDatabase.openDatabase(file.path, null, 0).use { db ->
                db.version = 1
                db.execSQL("INSERT INTO raw_record VALUES ('collection', ?, 'timeline', ?, ?)",
                    arrayOf(MainSpaces.collection.id, id, body))
            }
            repeat(2) {
                val rows = storage.open().forSubject(MainSpaces.collection, "timeline", subject)
                assertEquals(body, rows.single().json)
                storage.close()
            }
        } finally {
            storage.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun theDatabaseEnablesWriteAheadLogging() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val name = "wal-mode.db"
        context.deleteDatabase(name)
        val storage = AndroidRecordStorage(context, name)
        try {
            storage.open().saveLocal(listOf(RawRecord.read(MainSpaces.collection, "plants", json)))
            val db = android.database.sqlite.SQLiteDatabase.openDatabase(
                context.getDatabasePath(name).path,
                null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
            )
            val mode = db.use {
                it.rawQuery("PRAGMA journal_mode", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }
            assertEquals("wal", mode?.lowercase())
        } finally {
            storage.close()
            context.deleteDatabase(name)
        }
    }
}
