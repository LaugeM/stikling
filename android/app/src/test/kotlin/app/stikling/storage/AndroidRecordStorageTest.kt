package app.stikling.storage

import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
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
}
