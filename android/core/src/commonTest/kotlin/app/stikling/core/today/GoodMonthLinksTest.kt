package app.stikling.core.today

import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.plants.PlantQuery
import app.stikling.core.plants.PlantReader
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class GoodMonthLinksTest {
    @Test fun everyCountMatchesThePlantsItsLinkOpens() = runTest {
        fun id(n: Int) = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
        val first = LocalDate(2027, 1, 1)
        val collection = Json.parseToJsonElement("""{
            "settings":{"id":"$SETTINGS_ID","goodMonthsLine":true},
            "plants":[
                {"id":"${id(1)}","GoodMonths":{"Cuttings":[1,null,1],"Dividing":[1],"FutureKind":[1]}},
                {"id":"${id(2)}","goodMonths":{"Cuttings":[12,1],"Repotting":[1]}},
                {"id":"${id(3)}","goodMonths":{"Pruning":[1],"Dividing":[2]}},
                {"id":"${id(4)}","goodMonths":{"Pruning":[12]}},
                {"id":"${id(5)}","status":"Sold","goodMonths":{"Pruning":[1]}},
                {"id":"${id(6)}","livesElsewhere":true,"goodMonths":{"Dividing":[1]}},
                {"id":"${id(7)}","pottedWithPlantId":"${id(1)}","goodMonths":{"Cuttings":[1]}},
                {"id":"${id(8)}","deletedAt":"2026-12-01T10:00:00Z","goodMonths":{"Repotting":[1]}}
            ]
        }""").jsonObject
        // The two screens load their own read-only snapshot, just as on the device.
        val today = TodayStore(collection)
        val data = TodayLoader(today, today.person).load(today.space, first, TimeZone.UTC)
        assertEquals(0, data.unreadable)
        val hints = TodaySections.forDay(data, first, TimeZone.UTC).shown().goodMonthsNow
        val records = TodayStore(collection)
        val list = PlantReader(records, records.space, TimeZone.UTC).load("en")
        val expected = mapOf(GoodMonthKind.Cuttings to setOf(id(1), id(2)), GoodMonthKind.Repotting to setOf(id(2)),
            GoodMonthKind.Pruning to setOf(id(3)), GoodMonthKind.Dividing to setOf(id(1)))
        assertEquals(expected.map { (kind, ids) -> GoodMonthCount(kind, ids.size) }, hints)
        for (hint in hints) {
            val plants = list.filter(PlantQuery(goodFor = hint.kind), month = 1)
            assertEquals(expected.getValue(hint.kind), plants.map { it.plant.id }.toSet())
        }
    }
}
