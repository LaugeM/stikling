package app.stikling.core.plants

import app.stikling.core.model.PlantStatus
import app.stikling.core.today.TodayStore
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class PlantOrderTest {
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')

    @Test fun diedUsesTheSameStringEnumValuesAsAnImportedWebRecord() = runTest {
        val source = Json.parseToJsonElement("""
            {"plants":[{"id":"${id(1)}","nickname":"A","status":"Died","LeftBecause":"LostTrack","leftBecause":"2"},
                       {"id":"${id(2)}","nickname":"B","status":"Died","leftBecause":0},
                       {"id":"${id(3)}","nickname":"C","status":"Died","leftBecause":"1"},
                       {"id":"${id(4)}","nickname":"D","status":"Died","leftBecause":"0"}]}
        """).jsonObject
        val query = PlantQuery(status = PlantGroup.Gone, goneAs = PlantStatus.Died)
        for (language in listOf("da", "en")) {
            val store = TodayStore(source)
            val plants = PlantReader(store, store.space, TimeZone.UTC).load(language)
            val order = PlantOrder(plants, language, TimeZone.UTC, emptyMap()) { _, _, _ -> null }
            assertEquals(listOf("B", "D", "C", "A"), order.sorted(plants.filter(query), PlantSort.Name, query)
                .map { it.plant.nickname })
        }
    }

    @Test fun onlyTheDiedFilterGroupsByReasonBeforeSorting() = runTest {
        val store = TodayStore(Json.parseToJsonElement("""
            {"plants":[{"id":"${id(1)}","nickname":"A","status":"Died","leftBecause":"Pests","favourite":true},
                       {"id":"${id(2)}","nickname":"B","status":"Died","leftBecause":"Culled"},
                       {"id":"${id(3)}","nickname":"C","status":"Died","leftBecause":"LostTrack"},
                       {"id":"${id(4)}","nickname":"D","status":"Died"},
                       {"id":"${id(5)}","nickname":"E","status":"Died","favourite":true}]}
        """).jsonObject)
        val plants = PlantReader(store, store.space, TimeZone.UTC).load("en")
        val order = PlantOrder(plants, "en", TimeZone.UTC, emptyMap()) { _, _, _ -> null }
        val query = PlantQuery(status = PlantGroup.Gone, goneAs = PlantStatus.Died)
        val rows = plants.filter(query)
        for (sort in listOf(PlantSort.Name, PlantSort.Newest, PlantSort.LastActivity))
            assertEquals(listOf("D", "E", "C", "B", "A"), order.sorted(rows, sort, query).map { it.plant.nickname })
        assertEquals(listOf("A", "E", "B", "C", "D"),
            order.sorted(rows, PlantSort.Name, query.copy(goneAs = null)).map { it.plant.nickname })
        assertEquals(listOf("A", "B", "C", "D", "E"),
            order.table(rows, TableSettings(sort = "Name")) { _, _ -> "" }.map { it.plant.nickname })
    }

    @Test fun careIsReadOnceAndAnOlderReadingIsLeftOutAfterWatering() = runTest {
        val store = TodayStore(Json.parseToJsonElement("""
            {"plants":[{"id":"${id(1)}","nickname":"Aloe"},{"id":"${id(2)}","nickname":"Mint"},
                       {"id":"${id(3)}","nickname":"Rose"}],
             "careLogs":[{"id":"${id(4)}","plantId":"${id(2)}","kind":"Watered","occurredOn":"2026-03-02"},
                         {"id":"${id(5)}","plantId":"${id(3)}","kind":"ToppedUp","occurredOn":"2026-03-03"},
                         {"id":"${id(6)}","plantId":"${id(2)}","kind":"MoistureReading","moisture":2,"occurredOn":"2026-03-01"}]}
        """).jsonObject)
        val reader = PlantReader(store, store.space, TimeZone.UTC)
        val plants = reader.load("en")
        val activity = reader.activity()
        assertNull(activity.getValue(id(2)).moisture)
        val order = PlantOrder(plants, "en", TimeZone.UTC, activity) { _, _, _ -> null }
        fun ordered(settings: TableSettings) = order.table(plants.rows, settings) { _, _ -> error("Not a label") }
            .map { it.plant.nickname }
        val newest = TableSettings().tap("Watered")
        assertEquals(listOf("Rose", "Mint", "Aloe"), ordered(newest))
        assertEquals(listOf("Mint", "Rose", "Aloe"), ordered(newest.tap("Watered")))
        assertEquals(listOf("Rose", "Mint", "Aloe"), order.sorted(plants.rows, PlantSort.LastActivity).map { it.plant.nickname })
    }
}
