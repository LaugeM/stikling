package app.stikling.core.plants

import app.stikling.core.storage.*
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class TaggedElsewhereListTest {
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private fun plant(n: Int, fields: String) = """{"id":"${id(n)}",$fields}"""
    private fun fixture(vararg plants: String) = Json.parseToJsonElement(
        """{"plants":[${plants.joinToString(",")}]}""",
    ).jsonObject

    @Test
    fun onlyLivingAwayPlantsWithEverySelectedTagAreLinksAndTheyAreNeverBulkRows() = runTest {
        val store = TodayStore(fixture(
            plant(1, """"nickname":"Home","tags":["For swap","Rare"]"""),
            plant(2, """"nickname":"Zebra","favourite":true,"livesElsewhere":true,"tags":["For swap","Rare"]"""),
            plant(3, """"genus":"Aloe","species":"vera","LivesElsewhere":true,"Tags":[" rare ","for  SWAP"]"""),
            plant(4, """"nickname":"One tag","livesElsewhere":true,"tags":["Rare"]"""),
            plant(5, """"status":"Died","livesElsewhere":true,"tags":["Rare","For swap"]"""),
            plant(6, """"status":"Sold","livesElsewhere":true,"tags":["Rare","For swap"]"""),
            plant(7, """"status":"GivenAway","livesElsewhere":true,"tags":["Rare","For swap"]"""),
            plant(8, """"DeletedAt":"2026-01-03T00:00:00Z","livesElsewhere":true,"tags":["Rare","For swap"]"""),
        ))
        val list = PlantReader(store, store.space, TimeZone.UTC).load("en")
        val query = list.available(PlantQuery(tags = listOf("for  swap", "rare")))
        val links = list.taggedElsewhere(query.tags)
        assertEquals(listOf("Aloe vera", "Zebra"), links.map { it.name })
        assertEquals(listOf(id(3), id(2)), links.map { it.id })
        assertEquals(listOf(id(1)), list.filter(query).map { it.plant.id })
        assertEquals(listOf(id(1)), list.rows.map { it.plant.id })
        val noneHere = query.copy(search = "does not match")
        assertTrue(list.filter(noneHere).isEmpty())
        assertEquals(links, list.taggedElsewhere(noneHere.tags))
        assertTrue(list.taggedElsewhere(emptyList()).isEmpty())
        assertTrue(list.taggedElsewhere(listOf("Not present")).isEmpty())
    }

    @Test
    fun anAwayOnlyTagStaysValidOnTheSavedViewButIsNotAnOrdinaryPickerChoice() = runTest {
        val store = TodayStore(fixture(
            plant(1, """"nickname":"Home","tags":["Other"]"""),
            plant(2, """"nickname":"Fern","livesElsewhere":true,"tags":["Away only"]"""),
        ))
        val list = PlantReader(store, store.space, TimeZone.UTC).load("da")
        val query = list.available(PlantQuery(tags = listOf("AWAY ONLY")))
        assertEquals(listOf("AWAY ONLY"), query.tags)
        assertEquals(listOf("Other"), list.tagChoices(emptyList()))
        assertTrue(list.filter(query).isEmpty())
        assertEquals(id(2), list.taggedElsewhere(query.tags).single().id)
        assertTrue(list.taggedElsewhere(listOf("Other")).isEmpty())
    }

    @Test
    fun anotherCollectionWithTheSameIdsCannotSupplyAnOldLinkOrFilter() = runTest {
        val first = RecordSpace(RecordOwner.Collection, id(10))
        val next = RecordSpace(RecordOwner.Collection, id(11))
        val rows = mapOf(
            first to listOf(plant(1, """"nickname":"Fern","livesElsewhere":true,"tags":["One"]""")),
            next to listOf(plant(1, """"nickname":"Basil","livesElsewhere":true,"tags":["Two"]""")),
        )
        val store = object : RecordStore by TodayStore(fixture()) {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
                if (kind == "plants") rows.getValue(space).map { RawRecord.read(space, kind, it) } else emptyList()
        }
        val a = PlantReader(store, first, TimeZone.UTC).load("en")
        val b = PlantReader(store, next, TimeZone.UTC).load("en")
        val saved = a.available(PlantQuery(tags = listOf("ONE")))
        assertEquals("Fern", a.taggedElsewhere(saved.tags).single().name)
        assertTrue(b.available(saved).tags.isEmpty())
        assertTrue(b.taggedElsewhere(saved.tags).isEmpty())
        assertEquals("Basil", b.taggedElsewhere(listOf("two")).single().name)
    }
}
