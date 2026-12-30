package app.stikling.storage

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.photos.PhotoDestinations
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.storage.db.RecordDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone

class PhotoDestinationsStoreTest {
    @Test
    fun damagedRowsDoNotPreventSendingAWaitingPhotoToAnotherPlant() = runBlocking {
        val space = MainSpaces.collection
        val plant = "abcdef00-1234-4567-89ab-000000000001"
        val damaged = "abcdef00-1234-4567-89ab-000000000002"
        for (kind in listOf("photos", "plants", "propagations")) {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                RecordDatabase.Schema.create(driver)
                val db = RecordDatabase(driver)
                val store = SqlRecordStore(db, Dispatchers.IO)
                store.saveLocal(listOf(RawRecord.read(space, "plants", """{"id":"$plant","nickname":"Fern"}""")))
                db.rawRecordsQueries.putRaw("collection", space.id, kind, damaged, "{", null)

                val destinations = PhotoDestinations.load(store, space, TimeZone.UTC, "en")
                assertEquals(listOf(plant), destinations.search("Fern").map { it.id }, kind)
                assertEquals("{", db.rawRecordsQueries.selectRaw("collection", space.id, kind, damaged).executeAsOne())
            } finally {
                driver.close()
            }
        }
    }
}
