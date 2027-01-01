package app.stikling.core.propagations

import app.stikling.core.rooms.WindowDirection
import app.stikling.core.sync.CollectionRole
import app.stikling.core.storage.*
import app.stikling.core.storedRecord
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

class BatchProfileFactsTest {
    private val empty = TodayStore(JsonObject(emptyMap()))
    private val rows = mutableMapOf<RecordKey,RawRecord>()
    private val store = object : RecordStore by empty {
        override suspend fun find(key: RecordKey) = rows[key]
        override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
            ids.mapNotNull { rows[RecordKey(space, kind, it)] }
        override suspend fun list(space: RecordSpace, kind: String) = rows.values.filter { it.key.space == space && it.key.kind == kind }
    }
    private val reader = PropagationLoader(store, empty.space, TimeZone.UTC)
    private fun id(n: Int) = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private fun put(kind: String, n: Int, fields: String) {
        val record = storedRecord(empty.space, kind, """{"id":"${id(n)}",$fields}""", false)
        rows[record.key] = record
    }

    private val today = LocalDate(2026, 12, 17)
    private suspend fun batch() = assertNotNull(reader.load(today, "en").batch(id(1)))

    @Test fun finishedSeedUsesGerminationAndTheRecordedEndBeforeFallback() = runTest {
        put("propagations", 1, """"type":"Seed","stage":"Done","startedOn":"2026-12-01","firstRootOn":"2026-12-02",
            "firstGerminatedOn":"2026-12-04","rootedOn":"2026-12-05","finishedOn":"2026-12-11"""")
        assertEquals(BatchDuration(10, 3), batch().duration(today))
    }

    @Test fun unknownFinishStaysUnknownAndRootedIsTheLastResort() = runTest {
        put("propagations", 1, """"stage":"Failed","startedOn":"2026-12-12","rootedOn":"2026-12-14"""")
        assertEquals(BatchDuration(null, 2), batch().duration())
        assertEquals(BatchDuration(5, 2), batch().duration(today))
        put("propagations", 1, """"stage":"Done","startedOn":"2026-12-12","firstRootOn":"2026-12-10","finishedOn":"2026-12-11"""")
        assertEquals(BatchDuration(0, 0), batch().duration())
        put("propagations", 1, """"startedOn":"2026-12-12","firstRootOn":"2026-12-14"""")
        assertNull(batch().duration())
    }

    @Test fun sharedNumberSkipsOwnChildrenAndDeletedRowsForEveryRole() = runTest {
        put("propagations", 1, """"collectionNumber":"#17A","parentPlantId":"${id(2)}","source":"Nursery"""")
        put("plants", 2, """"nickname":"Mother","collectionNumber":"17a"""")
        put("plants", 3, """"collectionNumber":"17a","fromPropagationId":"${id(1)}"""")
        put("plants", 4, """"collectionNumber":"17a","deletedAt":"2026-12-15T00:00:00Z"""")
        put("propagations", 5, """"nickname":"Twin","CollectionNumber":"17a"""")
        put("sellers", 6, """"name":"Nursery"""")
        val batch = batch()
        assertEquals("Mother", batch.parentPlant)
        for (role in CollectionRole.entries) {
            val facts = reader.history(batch, role = role).profile
            assertNull(facts.seller)
            assertEquals(listOf(id(2) to false, id(5) to true), facts.clashes.map { it.id to it.isPropagation })
        }
    }

    @Test fun sourceAndSpotResolveLocallyWithRoomFallback() = runTest {
        put("propagations", 1, """"source":"my  nursery","placeId":"${id(3)}"""")
        put("places", 2, """"name":"Hall","windows":["East"]""")
        put("places", 3, """"name":"Shelf","roomId":"${id(2)}"""")
        put("placeReadings", 4, """"placeId":"${id(2)}","day":"2026-12-16","lux":9999,"temperatureC":19.5,"humidityPercent":60""")
        put("placeReadings", 5, """"placeId":"${id(3)}","day":"2026-12-15","lux":1234""")
        put("sellers", 6, """"name":"My Nursery"""")
        val facts = reader.profileFacts(batch(), "da")
        assertEquals(BatchSeller(id(6), "My Nursery"), facts.seller)
        assertEquals(listOf(WindowDirection.East), facts.windows)
        val reading = assertNotNull(facts.conditions)
        assertEquals(1234, reading.values.lux)
        assertEquals(60, reading.values.humidity)
        assertEquals("19.5", reading.values.temperatureC)
        assertEquals(LocalDate(2026, 12, 16), reading.day)
    }
}
