package app.stikling.core.rooms

import app.stikling.core.model.Place
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.shelves.SHELF_PHOTO_STRIP
import app.stikling.core.shelves.shelfPhotosOf
import app.stikling.core.today.Places
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.test.Test
import kotlin.test.assertEquals

/** The shelf photos a room or spot page shows, as the web's ShelfService.GetForPlaceAsync gives them. */
class RoomPagePhotosTest {
    private val zone = TimeZone.UTC
    private fun id(n: Int) = "b0000000-0000-4000-8000-" + n.toString().padStart(12, '0')

    private fun collection(): JsonObject = buildJsonObject {
        putJsonArray("places") {
            addJsonObject { put("id", id(1)); put("name", "Living room") }
            addJsonObject { put("id", id(2)); put("name", "Sill"); put("roomId", id(1)) }
            addJsonObject { put("id", id(3)); put("name", "Hall") }
            addJsonObject { put("id", id(4)); put("name", "Bathroom") }
        }
        putJsonArray("photos") {
            addJsonObject { put("id", id(11)); put("subjectType", "Place"); put("subjectId", id(1)); put("takenAt", "2026-01-03T12:00:00Z") }
            addJsonObject { put("id", id(12)); put("subjectType", "Place"); put("subjectId", id(2)); put("takenAt", "2026-01-05T12:00:00Z") }
            addJsonObject { put("id", id(13)); put("subjectType", "Place"); put("subjectId", id(3)); put("takenAt", "2026-01-09T12:00:00Z") }
            addJsonObject { put("id", id(14)); put("subjectType", "Place"); put("subjectId", id(1)); put("takenAt", "2026-01-01T12:00:00Z") }
            addJsonObject { put("id", id(15)); put("subjectType", "Plant"); put("subjectId", id(1)); put("takenAt", "2026-01-07T12:00:00Z") }
            addJsonObject {
                put("id", id(16)); put("subjectType", "Place"); put("subjectId", id(1))
                put("deletedAt", "2026-01-04T12:00:00Z"); put("takenAt", "2026-01-02T12:00:00Z")
            }
        }
    }

    @Test
    fun aRoomPageCountsItsSpotsPhotosNewestFirstAndLeavesOutOtherPlacesAndGoneOnes() = runTest {
        val store = TodayStore(collection())
        val page = RoomReader(store, store.space, zone).page(id(1), "en")!!
        assertEquals(listOf(id(12), id(11), id(14)), page.photos.map { it.id })
        assertEquals("Living room", page.name)
    }

    @Test
    fun aSpotShowsOnlyItsOwnPhotos() = runTest {
        val store = TodayStore(collection())
        val page = RoomReader(store, store.space, zone).page(id(2), "en")!!
        assertEquals(listOf(id(12)), page.photos.map { it.id })
    }

    @Test
    fun aRoomWithoutShelfPhotosShowsNone() = runTest {
        val store = TodayStore(collection())
        assertEquals(emptyList(), RoomReader(store, store.space, zone).page(id(4), "en")!!.photos.map { it.id })
    }

    @Test
    fun aHallShowsItsOwnPhotoOnlyAndTheStripTakesSixBeforeAllPhotos() = runTest {
        val store = TodayStore(collection())
        // What the hall's page shows is the hall's photo alone, never the living room's
        assertEquals(listOf(id(13)), RoomReader(store, store.space, zone).page(id(3), "en")!!.photos.map { it.id })
    }

    @Test
    fun theStripTakesSixPhotosBeforeAllPhotos() {
        val space = RecordSpace(RecordOwner.Collection, "collection")
        val room = Places(listOf(Place(id(1), name = "Living room")))
        assertEquals(SHELF_PHOTO_STRIP, 6)
        assertEquals(emptyList(), shelfPhotosOf(room, emptyList(), id(1), space, zone))
    }
}
