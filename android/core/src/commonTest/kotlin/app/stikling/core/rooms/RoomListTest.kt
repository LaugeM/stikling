package app.stikling.core.rooms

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
