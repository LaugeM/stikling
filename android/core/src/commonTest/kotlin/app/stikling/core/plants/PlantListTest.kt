package app.stikling.core.plants

import app.stikling.core.respelledRows
import app.stikling.core.goldenVectors
import app.stikling.core.today.TodayStore
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

open class PlantListTest {
    protected open fun spell(rows: JsonObject) = rows

    @Test
    fun theListReadsNumberedOrigins() = runTest {
        val store = TodayStore(Json.parseToJsonElement(
            """{"plants":[{"id":"abcdef00-1234-4567-89ab-000000000001","Origin":3}]}""").jsonObject)
        val rows = PlantReader(store, store.space, TimeZone.UTC).load("en")
        assertEquals("Gift", rows.filter(PlantQuery()).single().origin)
    }

    @Test
    fun webFiltersAndOrder() = runTest {
        val cases = Json.parseToJsonElement(goldenVectors("plant-list")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val input = case.getValue("input").jsonObject
            val store = TodayStore(spell(input.getValue("collection").jsonObject))
            val plants = PlantReader(store, store.space, TimeZone.UTC).load("en")
            val queries = Json.decodeFromJsonElement<List<PlantQuery>>(input.getValue("queries"))
            val expected = Json.decodeFromJsonElement<List<List<String>>>(case.getValue("expected"))
            assertEquals(expected, queries.map { query -> plants.filter(query).map { it.plant.id } })
            assertEquals("Kitchen / Shelf", plants.rows.first { it.problem }.location)
            assertEquals(listOf("Kitchen"), plants.rooms.map { it.name })
        }
    }

    @Test
    fun aProblemIsReadInAnyLetterCase() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        val store = TodayStore(Json.parseToJsonElement("""
            {"plants":[{"id":"${id(1)}"},{"id":"${id(2)}"},{"id":"${id(3)}"}],
             "problems":[{"id":"${id(4)}","subjectId":"${id(1)}","ClosedOn":"2026-12-10"},
               {"id":"${id(5)}","subjectId":"${id(2)}","DeletedAt":"2026-12-10T10:00:00Z"},
               {"id":"${id(6)}","SubjectId":"${id(3)}"}]}
        """).jsonObject)

        val rows = PlantReader(store, store.space, TimeZone.UTC).load("en").rows
        assertEquals(listOf(id(3)), rows.filter { it.problem }.map { it.plant.id })
    }

    @Test
    fun photosBelongToThisPlantOnly() = runTest {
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
    }
}

/** The same vectors with every field name spelled another way, so a read by an exact name shows. */
class RespelledPlantListTest : PlantListTest() {
    override fun spell(rows: JsonObject) = rows.respelledRows()
}
