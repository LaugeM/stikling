package app.stikling.core.rooms

import app.stikling.core.lights.RoomMeasure
import app.stikling.core.lights.label
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.goldenVectors
import app.stikling.core.model.Place
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.model.RecordReader
import app.stikling.core.today.Places
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNull

class RoomListTest {
    private val zone = TimeZone.UTC

    private fun reader(collection: JsonObject): RoomReader {
        val store = TodayStore(collection)
        return RoomReader(store, store.space, zone)
    }

    @Test
    fun stillToPlaceCountsOnlyLiveSubjectsInFormerRoomsAndResolvesMergedSpots() = runTest {
        fun id(n: Int) = "a0000000-0000-4000-8000-" + n.toString().padStart(12, '0')
        val before = "2026-01-03T08:00:00Z"
        val collection = buildJsonObject {
            putJsonArray("places") {
                addJsonObject { put("id", id(1)); put("name", "Former"); put("leftOn", "2026-01-03") }
                addJsonObject { put("id", id(2)); put("name", "Shelf"); put("roomId", id(1)) }
                addJsonObject { put("id", id(3)); put("name", "Merged shelf"); put("mergedIntoId", id(2)); put("deletedAt", before) }
                addJsonObject { put("id", id(4)); put("name", "Current") }
            }
            putJsonArray("plants") {
                addJsonObject { put("id", id(11)); put("placeId", id(3)) }
                addJsonObject { put("id", id(12)); put("placeId", id(2)); put("livesElsewhere", true) }
                addJsonObject { put("id", id(13)); put("placeId", id(2)); put("pottedWithPlantId", id(11)) }
                addJsonObject { put("id", id(14)); put("placeId", id(1)); put("deletedAt", before) }
                addJsonObject { put("id", id(15)); put("placeId", id(4)) }
            }
            putJsonArray("propagations") {
                addJsonObject { put("id", id(21)); put("placeId", id(1)) }
                addJsonObject { put("id", id(22)); put("placeId", id(1)); put("stage", "Done") }
                addJsonObject { put("id", id(23)); put("placeId", id(3)); put("stage", "Failed") }
            }
        }
        val index = reader(collection).index("da")
        assertEquals(2, index.stillToPlace)
        val old = index.oldRooms.single()
        assertEquals(id(1), old.id)
        assertEquals("2026-01-03", old.leftOn.toString())
        assertEquals(1, old.spots.single().plants)
        assertEquals(1, old.allPropagations)
        assertEquals(listOf(id(4)), index.rooms.map { it.id })
        assertEquals(1, index.rooms.single().allPlants)
        assertEquals(index.rooms, reader(collection).list("da"))
    }

    @Test
    fun aRoomShowsSixCardsPerPlaceAndOnlyOffersARoundForLiveContents() = runTest {
        fun id(n: Int) = "a0000000-0000-4000-8000-" + n.toString().padStart(12, '0')
        val before = "2026-01-03T08:00:00Z"
        val collection = buildJsonObject {
            putJsonArray("places") {
                addJsonObject { put("id", id(1)); put("name", "Room") }
                addJsonObject { put("id", id(2)); put("roomId", id(1)); put("name", "Shelf") }
                addJsonObject { put("id", id(3)); put("roomId", id(1)); put("name", "Shelf") }
                addJsonObject { put("id", id(4)); put("mergedIntoId", id(2)); put("deletedAt", before) }
                addJsonObject { put("id", id(5)); put("name", "Old"); put("leftOn", "2026-01-03") }
                addJsonObject { put("id", id(6)); put("roomId", id(5)); put("name", "Old shelf") }
                addJsonObject { put("id", id(7)); put("name", "Empty room") }
            }
            putJsonArray("plants") {
                for (n in 11..15) addJsonObject { put("id", id(n)); put("nickname", "P$n"); put("placeId", id(4)) }
                addJsonObject { put("id", id(16)); put("nickname", "Other"); put("placeId", id(3)) }
                addJsonObject { put("id", id(17)); put("placeId", id(6)) }
            }
            putJsonArray("propagations") {
                // A plant and cutting can share an id without sharing a destination.
                for (n in 11..12) addJsonObject { put("id", id(n)); put("nickname", "C$n"); put("placeId", id(2)) }
                addJsonObject { put("id", id(18)); put("placeId", id(7)); put("stage", "Done") }
            }
        }
        for (language in listOf("da", "en")) {
            val page = checkNotNull(reader(collection).page(id(1), language))
            assertTrue(page.hasRound)
            val groups = page.groups.associateBy { it.spot?.id }
            assertEquals(emptyList(), groups.getValue(null).cards)
            val shelf = groups.getValue(id(2))
            assertEquals(listOf("P11", "P12", "P13", "P14", "P15", "C11"), shelf.shown(false).map { it.nickname })
            assertEquals("C12", shelf.shown(true).last().nickname)
            assertEquals(listOf("Other"), groups.getValue(id(3)).cards.map { it.nickname })
            // Opening the old alias resolves to its spot, not to the whole room.
            val spot = checkNotNull(reader(collection).page(id(4), language))
            assertTrue(spot.hasRound)
            assertEquals(id(2), spot.place.id)
            assertEquals(shelf.cards, spot.groups.single().cards)
            for (n in 5..7) assertEquals(false, checkNotNull(reader(collection).page(id(n), language)).hasRound)
        }
    }

    @Test
    fun aboutReadsEachMeasureAtItsPlaceAndBorrowsOnlyWhatIsMissing() = runTest {
        fun id(n: Int) = "c0000000-0000-4000-8000-" + n.toString().padStart(12, '0')
        val before = "2026-10-01T04:00:00Z"
        val collection = buildJsonObject {
            putJsonArray("places") {
                addJsonObject { put("id", id(1)); put("name", "Room") }
                addJsonObject { put("id", id(2)); put("name", "Shelf"); put("roomId", id(1)) }
                addJsonObject { put("id", id(3)); put("mergedIntoId", id(2)); put("deletedAt", before) }
                addJsonObject { put("id", id(4)); put("name", "Other shelf"); put("roomId", id(1)) }
                addJsonObject { put("id", id(5)); put("name", "Empty room") }
                addJsonObject { put("id", id(6)); put("deletedAt", before) }
            }
            putJsonArray("placeReadings") {
                addJsonObject { put("id", id(11)); put("PlaceId", id(1)); put("day", "2026-12-10")
                    put("lux", 8000); put("temperatureC", 19.5); put("time", "17:32:00") }
                // A room must not borrow a humidity from any of its spots.
                addJsonObject { put("id", id(12)); put("placeId", id(4)); put("day", "2026-12-11"); put("humidityPercent", 82) }
                // At a spot, even an older reading of its own outranks another in the room.
                addJsonObject { put("id", id(13)); put("placeId", id(3)); put("day", "2026-10-03");
                    put("lux", 321); put("time", "12:04"); put("createdAt", before) }
                addJsonObject { put("id", id(14)); put("placeId", id(2)); put("day", "2026-10-03")
                    put("lux", 10); put("Lux", 1076); put("time", "12:04"); put("createdAt", "2026-10-03T08:01:00Z") }
                addJsonObject { put("id", id(15)); put("placeId", id(2)); put("day", "2026-10-03")
                    put("lux", 1); put("createdAt", "2026-12-10T00:00:00Z") }
                addJsonObject { put("id", id(16)); put("placeId", id(2)); put("day", "2026-10-02"); put("lux", 88); put("time", "23:59") }
                addJsonObject { put("id", id(17)); put("placeId", id(2)); put("day", "2026-12-11"); put("humidityPercent", 1); put("deletedAt", before) }
                addJsonObject { put("id", id(18)); put("placeId", id(6)); put("day", "2026-12-11"); put("humidityPercent", 7) }
                addJsonObject { put("id", id(19)); put("placeId", id(2)); put("day", "2027-01-11") }
                addJsonObject { put("id", id(20)); put("placeId", id(3)); put("day", "2026-10-03"); put("lux", 0); put("time", "12:05") }
            }
        }
        // Every load uses only the provided local collection, and never reads a kind twice.
        suspend fun about(n: Int) = reader(collection).page(id(n), "da", withReadings = true)!!.conditions!!
        val here = about(1)
        assertEquals(setOf(RoomMeasure.Light, RoomMeasure.Temperature), here.keys)
        assertTrue(here.values.none { it.fromRoom })
        val shelf = about(2)
        assertEquals(shelf, about(3))
        assertEquals(id(20), shelf.getValue(RoomMeasure.Light).row.id)
        assertEquals(false, shelf.getValue(RoomMeasure.Light).fromRoom)
        assertEquals(id(11), shelf.getValue(RoomMeasure.Temperature).row.id)
        assertTrue(shelf.getValue(RoomMeasure.Temperature).fromRoom)
        assertNull(shelf[RoomMeasure.Humidity])
        assertEquals("0 lux", shelf.getValue(RoomMeasure.Light).row.values.label(RoomMeasure.Light, PlantFormUnits()))
        val imperial = PlantFormUnits(inches = true, fahrenheit = true, danish = true)
        assertEquals("67,1 °F", shelf.getValue(RoomMeasure.Temperature).row.values.label(RoomMeasure.Temperature, imperial))
        assertEquals("743 fc", here.getValue(RoomMeasure.Light).row.values.label(RoomMeasure.Light, imperial))
        assertTrue(about(5).isEmpty())
        assertNull(reader(collection).page(id(6), "da", withReadings = true))

        // Without the 12:05 reading, the two 12:04 readings tie on time and the newer creation wins.
        val tied = JsonObject(collection + ("placeReadings" to JsonArray(collection.getValue("placeReadings").jsonArray.dropLast(1))))
        assertEquals(id(14), reader(tied).page(id(2), "en", withReadings = true)!!
            .conditions!!.getValue(RoomMeasure.Light).row.id)
        val store = TodayStore(collection)
        assertNull(RoomReader(store, store.space, zone).page(id(1), "en")!!.conditions)
        assertTrue("placeReadings" !in store.reads)
    }

    @Test
    fun rooms() = runTest {
        val cases = Json.parseToJsonElement(goldenVectors("rooms")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val input = case.getValue("input").jsonObject
            val collection = input.getValue("collection").jsonObject
            val asked = input.getValue("pages").jsonArray.map { it.jsonPrimitive.content }
            val expected = case.getValue("expected").jsonObject

            // Room.List counts every record it is given, gone and finished ones included
            val list = everyRecord(collection)
            assertEquals(expected.getValue("list"), buildJsonArray { list.forEach { add(roomJson(it)) } }, name)
            assertEquals(
                expected.getValue("inUse"),
                buildJsonArray { Room.inUse(list).forEach { add(roomJson(it)) } },
                name,
            )
            val pages = asked.map { id -> pageJson(id, reader(collection).page(id, "en")) }
            assertEquals(expected.getValue("pages"), JsonArray(pages), name)

            // The Rooms screen counts as the web's Rooms page does, and a spot as its own page does
            val shown = reader(collection).list("en")
            assertEquals(
                expected.getValue("home"),
                buildJsonArray {
                    shown.sortedBy { it.id }.forEach {
                        addJsonObject {
                            put("id", it.id)
                            put("plants", it.allPlants)
                            put("propagations", it.allPropagations)
                        }
                    }
                },
                name,
            )
            for (spot in shown.flatMap { it.spots }) {
                val page = reader(collection).page(spot.id, "en")!!
                assertEquals(page.plants.size to page.propagations.size, spot.plants to spot.propagations, name)
            }
        }
    }

    private fun everyRecord(collection: JsonObject): List<Room> {
        val records = RecordReader(zone)
        fun all(kind: String) = collection[kind]?.jsonArray.orEmpty().map { it.jsonObject }
        return Room.list(
            Places(all("places").mapNotNull { records.decode<Place>(it, keepMerges = true) }),
            all("plants").mapNotNull { records.decode<Plant>(it) },
            all("propagations").mapNotNull { records.decode<Propagation>(it) },
            "en",
        )
    }

    @Test
    fun anUnreadablePlaceDoesNotStopTheList() = runTest {
        val collection = buildJsonObject {
            putJsonArray("places") {
                addJsonObject {
                    put("id", "abcdef00-1234-4567-89ab-000000000001")
                    put("name", "Living room")
                    put("aFieldThisVersionDoesNotKnow", "kept")
                }
                addJsonObject {
                    put("id", "abcdef00-1234-4567-89ab-000000000002")
                    put("name", "Broken room")
                    put("leftOn", 42)
                }
            }
        }
        val rooms = reader(collection).list("en")
        assertEquals(listOf("Living room"), rooms.map { it.name })
    }

    private fun roomJson(room: Room) = buildJsonObject {
        put("id", room.id)
        put("name", room.name)
        put("plants", room.plants)
        put("propagations", room.propagations)
        put("allPlants", room.allPlants)
        put("allPropagations", room.allPropagations)
        put("total", room.total)
        put("leftOn", room.leftOn?.toString())
        putJsonArray("spots") {
            for (spot in room.spots) addJsonObject {
                put("id", spot.id)
                put("name", spot.name)
                put("place", spot.place)
                put("plants", spot.plants)
                put("propagations", spot.propagations)
                put("total", spot.total)
            }
        }
    }

    private fun pageJson(asked: String, view: RoomPageView?) = buildJsonObject {
        put("asked", asked)
        if (view == null) {
            put("gone", true)
            return@buildJsonObject
        }
        put("gone", false)
        put("id", view.place.id)
        put("name", view.name)
        put("roomId", view.room?.id)
        put("roomIsOutdoors", view.roomIsOutdoors)
        putJsonArray("spots") {
            for (spot in view.spots) addJsonObject {
                put("id", spot.id)
                put("name", spot.name)
                put("plants", spot.plants)
                put("propagations", spot.propagations)
            }
        }
        putJsonArray("plants") {
            for (plant in view.plants) addJsonObject {
                put("id", plant.plant.id)
                put("spotName", plant.spotName)
            }
        }
        putJsonArray("propagations") {
            for (propagation in view.propagations) addJsonObject {
                put("id", propagation.propagation.id)
                put("spotName", propagation.spotName)
            }
        }
    }
}
