package app.stikling.core.plants

import app.stikling.core.today.TodayStore
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class PlantOrderTest {
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')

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
