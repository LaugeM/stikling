package app.stikling.core.rooms

import app.stikling.core.goldenVectors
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
    fun rooms() = runTest {
        val cases = Json.parseToJsonElement(goldenVectors("rooms")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val input = case.getValue("input").jsonObject
            val collection = input.getValue("collection").jsonObject
            val asked = input.getValue("pages").jsonArray.map { it.jsonPrimitive.content }
            val expected = case.getValue("expected").jsonObject

            val list = reader(collection).list("en")
            assertEquals(expected.getValue("list"), buildJsonArray { list.forEach { add(roomJson(it)) } }, name)
            assertEquals(
                expected.getValue("inUse"),
                buildJsonArray { Room.inUse(list).forEach { add(roomJson(it)) } },
                name,
            )
            val pages = asked.map { id -> pageJson(id, reader(collection).page(id, "en")) }
            assertEquals(expected.getValue("pages"), JsonArray(pages), name)
        }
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
