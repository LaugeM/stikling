package app.stikling.core.plants

import app.stikling.core.goldenVectors
import app.stikling.core.today.TodayStore
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class PlantListTest {
    @Test
    fun webFiltersAndOrder() = runTest {
        val cases = Json.parseToJsonElement(goldenVectors("plant-list")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val input = case.getValue("input").jsonObject
            val store = TodayStore(input.getValue("collection").jsonObject)
            val plants = PlantReader(store, store.space, TimeZone.UTC).load("en")
            val queries = Json.decodeFromJsonElement<List<PlantQuery>>(input.getValue("queries"))
            val expected = Json.decodeFromJsonElement<List<List<String>>>(case.getValue("expected"))
            assertEquals(expected, queries.map { query -> plants.filter(query).map { it.plant.id } })
            assertEquals("Kitchen / Shelf", plants.rows.first { it.problem }.location)
            assertEquals(listOf("Kitchen"), plants.rooms.map { it.name })
        }
    }

    @Test
    fun photosAndHistoryBelongToThisPlantOnly() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        val store = TodayStore(Json.parseToJsonElement("""
            {
              "plants": [
                {"id":"${id(1)}","coverPhotoId":"${id(5)}","medium":"Future","notes":"Keep me"},
                {"id":"${id(2)}","status":"Future","tags":[null,42]}
              ],
              "photos": [
                {"id":"${id(3)}","subjectId":"${id(1)}","takenAt":"2026-03-01T10:00:00Z"},
                {"id":"${id(4)}","subjectId":"${id(1)}","isReference":true},
                {"id":"${id(5)}","subjectId":"${id(1)}","takenAt":"2026-02-01T10:00:00Z","description":"Leaf"},
                {"id":"${id(6)}","subjectId":"${id(1)}","deletedAt":"2026-03-02T10:00:00Z"},
                {"id":"${id(7)}","subjectId":"${id(1)}","subjectType":"Propagation"}
              ],
              "timeline": [
                {"id":"${id(16)}","subjectId":"${id(1)}","kind":"Change","event":"LookedOver","text":"Looked over","occurredAt":"2026-02-02T10:00:00Z"},
                {"id":"${id(17)}","subjectId":"${id(1)}","kind":"Created","text":"Added to collection"},
                {"id":"${id(8)}","subjectId":"${id(1)}","kind":"Note","text":"Earlier","occurredAt":"2026-02-01T12:00:00+02:00"},
                {"id":"${id(9)}","subjectId":"${id(1)}","kind":"Note","text":"Later","occurredAt":"2026-02-01T11:00:00Z"},
                {"id":"${id(10)}","subjectId":"${id(1)}","kind":"Note","text":"Gone","deletedAt":"2026-02-02T10:00:00Z"},
                {"id":"${id(11)}","subjectId":"${id(1)}","subjectType":"Future","kind":"Note","text":"Other"}
              ],
              "careLogs": [
                {"id":"${id(12)}","plantId":"${id(1)}","kind":"Future","occurredOn":"invalid","notes":"Still here"},
                {"id":"${id(13)}","plantId":"${id(1)}","kind":"MoistureReading","moisture":0,"occurredOn":"2026-03-01"},
                {"id":"${id(14)}","plantId":"${id(2)}","kind":"Watered"},
                {"id":"${id(15)}","plantId":"${id(1)}","kind":"Watered","deletedAt":"2026-03-02T11:00:00Z"}
              ]
            }
        """).jsonObject)
        val reader = PlantReader(store, store.space, TimeZone.UTC)
        val plants = reader.load("da")
        val row = plants.filter(PlantQuery()).single()
        assertEquals(2, plants.filter(PlantQuery(PlantGroup.All)).size)
        assertTrue(plants.filter(PlantQuery(PlantGroup.Gone)).isEmpty())
        assertNull(row.medium)
        assertEquals("Keep me", row.notes)
        assertEquals(listOf(id(3), id(5)), row.pictures.map { it.id })
        assertEquals("Leaf", row.cover?.description)
        assertFalse("careLogs" in store.reads)
        val history = reader.history(row.plant.id)
        assertEquals(listOf("Later", "Earlier"), history.notes.map { it.text })
        assertEquals(listOf(id(13), "visit-" + id(16), id(12)), history.care.map { it.id })
        assertTrue(history.care[1].lookedOver)
        assertEquals(0, history.care.first().moisture)
        assertNull(history.care.last().kind)
        assertEquals("Still here", history.care.last().notes)
    }
}
