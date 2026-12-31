package app.stikling.core.plants

import app.stikling.core.respelledRows
import app.stikling.core.goldenVectors
import app.stikling.core.today.TodayStore
import app.stikling.core.model.LightLevel
import app.stikling.core.names.ViewLikes
import app.stikling.core.names.ViewPick
import app.stikling.core.today.GoodMonthKind
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.datetime.LocalDate
import app.stikling.core.model.FloweringStage
import kotlinx.serialization.json.*

open class PlantListTest {
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    protected open fun spell(rows: JsonObject) = rows

    @Test
    fun tagsLightAndGoodMonthsNarrowTheSameList() = runTest {
        val store = TodayStore(Json.parseToJsonElement("""
            {"places":[{"id":"${id(4)}","name":"Hall"},{"id":"${id(5)}","name":"Shelf","roomId":"${id(4)}"}],
             "growLights":[{"id":"${id(6)}","placeId":"${id(4)}"}],
             "plants":[{"id":"${id(1)}","tags":["Red","Big"],"placeId":"${id(5)}","Light":"Low",
               "likesLight":"Medium","GoodMonths":{"Cuttings":[2,7]},"origin":"Propagated"},
               {"id":"${id(2)}","tags":["Red"],"light":"Medium","goodMonths":{"Pruning":[2]}}]}
        """).jsonObject)
        val list = PlantReader(store, store.space, TimeZone.UTC).load("en")
        val query = PlantQuery(tags = listOf("red", "big"), lightAt = LightLevel.Low,
            underGrowLight = true, goodFor = GoodMonthKind.Cuttings, likes = ViewLikes.DarkerThanItLikes,
            spot = id(5), picks = listOf(ViewPick(null, "Cutting")))
        assertEquals(id(1), list.filter(query, 2).single().plant.id)
        assertTrue(list.filter(query, 3).isEmpty())
        assertEquals(id(2), list.filter(PlantQuery(goodFor = GoodMonthKind.Pruning), 2).single().plant.id)
        assertEquals(1, list.filter(PlantQuery(tags = listOf("red", "BIG"))).size)
        assertEquals(1, list.filter(PlantQuery(underGrowLight = true)).size)
        assertEquals(query, Json.decodeFromString<PlantQuery>(Json.encodeToString(query)))
    }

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
            assertEquals(expected, queries.map { query -> plants.filter(query, month = 2).map { it.plant.id } })
            assertEquals("Kitchen / Shelf", plants.rows.first { it.problem }.location)
            assertEquals(listOf("Kitchen"), plants.rooms.map { it.name })
        }
    }

    @Test
    fun aPlantsLinkToASpotIncludesItsMergedNamesButNotTheRestOfTheRoom() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        val store = TodayStore(spell(Json.parseToJsonElement("""
            {"places":[{"id":"${id(1)}","name":"Room"},
                {"id":"${id(2)}","roomId":"${id(1)}","name":"Sill"},
                {"id":"${id(3)}","mergedIntoId":"${id(2)}","deletedAt":"2026-02-01T10:00:00Z"},
                {"id":"${id(4)}","name":"Empty room"}],
             "plants":[{"id":"${id(11)}","placeId":"${id(1)}"},
                {"id":"${id(12)}","placeId":"${id(2)}"},
                {"id":"${id(13)}","placeId":"${id(3)}"},
                {"id":"${id(14)}","placeId":"${id(2)}","status":"Died"},
                {"id":"${id(15)}","placeId":"${id(2)}","livesElsewhere":true}]}
        """).jsonObject))
        val plants = PlantReader(store, store.space, TimeZone.UTC).load("en")
        fun activeIn(place: Int) = plants.filter(PlantQuery(room = id(place))).map { it.plant.id }.toSet()
        assertEquals(setOf(id(12), id(13)), activeIn(2))
        assertEquals(activeIn(2), activeIn(3))
        assertEquals(setOf(id(11), id(12), id(13)), activeIn(1))
        assertTrue(activeIn(4).isEmpty())
    }

    @Test
    fun aProblemIsReadInAnyLetterCase() = runTest {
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
    fun onlyARecentOpenFloweringOnAPlantInTheCollectionGetsABadge() = runTest {
        val store = TodayStore(spell(Json.parseToJsonElement("""
            {"plants":[{"id":"${id(1)}"},{"id":"${id(2)}"},{"id":"${id(3)}"},{"id":"${id(4)}"},
                {"id":"${id(5)}","status":"Sold"},{"id":"${id(6)}","pottedWithPlantId":"${id(1)}"},{"id":"${id(7)}"}],
             "floweringMarks":[
                {"id":"${id(11)}","plantId":"${id(1)}","stage":"Buds","on":"2026-03-01"},
                {"id":"${id(12)}","plantId":"${id(2)}","stage":"InFlower","on":"2026-02"},
                {"id":"${id(13)}","plantId":"${id(3)}","stage":"InFlower","on":"2025-03-01"},
                {"id":"${id(14)}","plantId":"${id(4)}","stage":"InFlower","on":"2026-02-01"},
                {"id":"${id(15)}","plantId":"${id(4)}","stage":"Done","on":"2026-02-14"},
                {"id":"${id(16)}","plantId":"${id(5)}","stage":"InFlower","on":"2026-02-01"},
                {"id":"${id(17)}","plantId":"${id(6)}","stage":"InFlower","on":"2026-02-01"},
                {"id":"${id(18)}","plantId":"${id(7)}","stage":"InFlower","on":"2026-02-01","deletedAt":"2026-03-01T10:00:00Z"}]}
        """).jsonObject))
        val list = PlantReader(store, store.space, TimeZone.UTC).load("en", LocalDate(2026, 3, 10))
        val badges = list.rows.mapNotNull { row -> list.floweringBadge(row)?.let { row.plant.id to it } }.toMap()
        assertEquals(mapOf(id(1) to FloweringStage.Buds, id(2) to FloweringStage.InFlower), badges)
        assertFalse("timeline" in store.reads)
    }

    @Test
    fun photosBelongToThisPlantOnly() = runTest {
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
