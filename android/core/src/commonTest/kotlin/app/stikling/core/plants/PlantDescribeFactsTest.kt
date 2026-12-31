package app.stikling.core.plants

import app.stikling.core.model.GrowingMedium
import app.stikling.core.propagations.PropagationLoader
import app.stikling.core.propagations.experimentResult
import app.stikling.core.rooms.WindowDirection
import app.stikling.core.sync.CollectionRole
import app.stikling.core.storage.*
import app.stikling.core.storedRecord
import app.stikling.core.today.TodayStore
import app.stikling.core.today.UpdateAction
import app.stikling.core.today.UpdateTrend
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

class PlantDescribeFactsTest {
    private val empty = TodayStore(JsonObject(emptyMap()))
    private val rows = mutableMapOf<RecordKey,RawRecord>()
    private val store = object : RecordStore by empty {
        override suspend fun find(key: RecordKey) = rows[key]
        override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
            ids.mapNotNull { rows[RecordKey(space, kind, it)] }
        override suspend fun list(space: RecordSpace, kind: String) = rows.values.filter { it.key.space == space && it.key.kind == kind }
    }
    private val reader = PlantReader(store, empty.space, TimeZone.UTC)
    private fun id(n: Int) = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private fun put(kind: String, n: Int, fields: String) {
        val record = storedRecord(empty.space, kind, """{"id":"${id(n)}",$fields}""", false)
        rows[record.key] = record
    }

    @Test fun ownLightWinsButMissingMeasuresAndWindowsFallBackToTheRoom() = runTest {
        put("plants",1,""""placeId":"${id(3)}","LIGHT":"Dark","Light":"BrightIndirect","likesHumidity":"High","likesWater":"DryPartly","lowestTemperature":7.5,"growingSeason":"Summer","restHow":"Drier"""")
        put("places",2,""""name":"Private room","windows":["South","West"]""")
        put("places",3,""""name":"Private spot","roomId":"${id(2)}"""")
        put("placeReadings",4,""""placeId":"${id(2)}","day":"2026-12-16","lux":9999,"temperatureC":19.5,"humidityPercent":60""")
        put("placeReadings",5,""""placeId":"${id(3)}","day":"2026-12-10","lux":1234,"window":"private","notes":"private"""")
        put("placeReadings",6,""""placeId":"${id(3)}","day":"2026-12-17","lux":777,"deletedAt":"2026-12-17T00:00:00Z"""")
        val facts = assertNotNull(reader.describe(id(1),"en"))
        assertEquals("BrightIndirect", facts.light)
        assertEquals(listOf("DryPartly","High","7.5","Summer","Drier"), listOf(facts.likesWater,facts.likesHumidity,facts.lowestC,facts.season,facts.rest))
        assertEquals(listOf(WindowDirection.South,WindowDirection.West), facts.windows)
        val c = assertNotNull(facts.conditions)
        assertEquals(1234,c.values.lux); assertEquals("19.5",c.values.temperatureC); assertEquals(60,c.values.humidity)
        assertEquals(LocalDate.parse("2026-12-16"),c.day)
    }

    @Test fun theOriginUsesTheStoryIncludingAncestorsAndASellerButPriceIsSeparateAndOnlyForPurchases() = runTest {
        put("plants",1,""""origin":"Purchased","pricePaid":79.50,"sellerId":"${id(4)}","source":"Old name","raisedAs":"Cutting","acquiredOn":"2026-12","parentPlantId":"${id(2)}","fromPropagationId":"${id(5)}"""")
        put("plants",2,""""nickname":"Mother","parentPlantId":"${id(3)}"""")
        put("plants",3,""""nickname":"Grandmother","parentPlantId":"${id(1)}"""")
        put("sellers",4,""""name":"New nursery"""")
        put("propagations",5,""""type":"Leaf"""")
        val facts = assertNotNull(reader.describe(id(1),"en"))
        assertEquals(StoryOrigin("Purchased","Cutting","2026-12","New nursery","Mother","Leaf",StoryGeneration(2,"Grandmother")),facts.origin)
        assertEquals("79.5",facts.paid)
        put("plants",1,""""origin":"Gift","pricePaid":79.5""")
        assertNull(reader.describe(id(1),"da")!!.paid)
        put("plants",1,""""origin":"Purchased","pricePaid":0""")
        assertEquals("0",reader.describe(id(1),"en")!!.paid)
    }

    @Test fun aViewerReadsTheSamePlantAcrossItsFamilyExperimentAndPrivateDescription() = runTest {
        val today = LocalDate(2026, 12, 17)
        put("plants", 1, """"nickname":"Fern","parentPlantId":"${id(2)}","origin":"Purchased","pricePaid":19.75""")
        put("plants", 2, """"nickname":"Mother at a friend’s","livesElsewhere":true""")
        // A batch and a plant may have the same id without being the same relative.
        put("propagations", 2, """"nickname":"First cutting","parentPlantId":"${id(1)}","experiment":"Tray","medium":"Water","startedOn":"2026-12-10","initialCount":2""")
        put("propagations", 3, """"parentPlantId":"${id(1)}","experiment":"Tray","medium":"Soil","startedOn":"2026-12-15","initialCount":1""")

        assertEquals(listOf(id(1)), reader.load("en").rows.map { it.plant.id })
        val profile = assertNotNull(reader.page(id(1), "en", null, CollectionRole.Viewer, today))
        assertEquals("Mother at a friend’s", profile.parent?.plant?.nickname)
        assertEquals(PlantPage.LastTaken(LocalDate(2026, 12, 15), 3), profile.lastTaken(today))
        val batches = PropagationLoader(store, empty.space, TimeZone.UTC).load(today, "en")
        val result = assertNotNull(batches.experimentResult("Tray", "en"))
        assertEquals(mapOf(GrowingMedium.Water to 2, GrowingMedium.Soil to 1), result.rows.associate { it.medium to it.total })
        val description = assertNotNull(reader.describe(id(1), "en"))
        assertEquals("Mother at a friend’s", description.origin.parent)
        assertEquals("19.75", description.paid)
        assertEquals(setOf(DescribePart.Room, DescribePart.CameFrom, DescribePart.Price, DescribePart.Tags),
            DescribePart.entries.filterNot(PlantDescription::onAtFirst).toSet())
    }

    @Test fun problemsAndUpdatesBelongToThisPlantOnly() = runTest {
        put("plants",1,""""origin":"Unknown"""")
        put("problems",2,""""subjectId":"${id(1)}","startedOn":"2026-12-01","note":" The leaf ","signs":["Drooping"]""")
        put("problems",3,""""subjectId":"${id(1)}","subjectType":"Propagation","note":"Not this plant"""")
        put("problems",4,""""subjectId":"${id(1)}","closedOn":"2026-12-09","note":"Closed"""")
        put("problemUpdates",5,""""problemId":"${id(2)}","occurredOn":"2026-12-12","TrEnD":"Better","did":["MovedIt","FutureAction"],"note":"A new leaf"""")
        put("problemUpdates",6,""""problemId":"${id(3)}","note":"Not this problem"""")
        put("problemUpdates",7,""""problemId":"${id(2)}","note":"Gone","deletedAt":"2026-12-13T00:00:00Z"""")
        val facts = assertNotNull(reader.describe(id(1),"da"))
        assertTrue(facts.origin.isEmpty); assertNull(facts.light); assertNull(facts.paid); assertNull(facts.conditions)
        val problem = facts.problems.single()
        assertEquals("The leaf",problem.note)
        assertEquals(DescribeProblemUpdate(LocalDate.parse("2026-12-12"),UpdateTrend.Better,listOf(UpdateAction.MovedIt),"A new leaf"), problem.updates.single())
        assertNull(reader.describe(id(99),"en"))
    }
}
