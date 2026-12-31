package app.stikling.round

import app.stikling.core.model.Place
import app.stikling.core.today.Places
import app.stikling.maps.MapLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MapRoundRequestTest {
    @Test fun savedRoomRoundKeepsItsStartingSpotAndReadsOldRoundsToo() {
        val fromMap = RoundRequest.Room("room-a", start = "spot-b")
        assertEquals(fromMap, RoundRequest.restore(fromMap.save()))
        assertEquals(RoundRequest.Room("room-a", daily = true), RoundRequest.restore("room:room-a:true"))
        assertEquals("room:room-a:true", RoundRequest.Room("room-a", daily = true).save())
    }

    private val places = Places(listOf(
        Place("room-a", "Kitchen"),
        Place("spot-b", "Windowsill", roomId = "room-a"),
        Place("room-c", "Living room"),
        Place("spot-d", "Shelf", roomId = "room-c"),
    ))

    @Test fun wholeRoomMapRoundRetainsItsOriginWithoutAStartingSpot() {
        val original = RoundRequest.Room("room-a", origin = RoomRoundOrigin.Map)
        val restored = RoundRequest.restore(original.save()) as RoundRequest.Room
        assertEquals(original, restored)
        assertNull(restored.startSpot(places))
        assertEquals("Kitchen", restored.backPlaceName(places))
        assertEquals(false, restored.daily)
    }

    @Test fun spotMapRoundRetainsItsOriginAndFullNameAfterRestoration() {
        val original = RoundRequest.Room("room-a", start = "spot-b", origin = RoomRoundOrigin.Map)
        val restored = RoundRequest.restore(original.save()) as RoundRequest.Room
        assertEquals(original, restored)
        assertEquals("spot-b", restored.startSpot(places))
        assertEquals("Kitchen / Windowsill", restored.backPlaceName(places))
    }

    @Test fun anInvalidOrGoneSpotDoesNotNameAnotherRoomAndFallsBackToTheOriginalRoom() {
        for (start in listOf("room-a", "spot-d", "missing", null)) {
            val request = RoundRequest.Room("room-a", start = start, origin = RoomRoundOrigin.Map)
            assertNull(request.startSpot(places))
            assertEquals("Kitchen", request.backPlaceName(places))
        }
        assertNull(RoundRequest.Room("missing", start = "spot-b", origin = RoomRoundOrigin.Map).backPlaceName(places))
    }

    @Test fun allTodayRequestsRetainTheirOwnOriginAndDailySemantics() {
        for (request in listOf(RoundRequest.Due, RoundRequest.Next, RoundRequest.Back)) {
            assertEquals(request, RoundRequest.restore(request.save()))
        }
        val daily = RoundRequest.restore("room:room-a:true") as RoundRequest.Room
        assertEquals(RoomRoundOrigin.Other, daily.origin)
        assertEquals(true, daily.daily)
        assertEquals("room:room-a:true", daily.save())
        assertNull(daily.backPlaceName(places))
        assertNull(RoundRequest.Room("room-a").backPlaceName(places))
    }

    @Test fun roomPageRoundKeepsOnlyItsOwnPlaceAndNamesItAfterARestart() {
        for (id in listOf("room-a", "spot-b")) {
            val request = RoundRequest.Room(id, origin = RoomRoundOrigin.RoomPage)
            val restored = RoundRequest.restore(request.save()) as RoundRequest.Room
            assertEquals(request, restored)
            assertEquals(id, restored.placeId)
            assertEquals(places.nameOf(id), restored.backPlaceName(places))
            assertNull(restored.startSpot(places))
            assertEquals(false, restored.daily)
        }
        assertEquals(RoomRoundOrigin.Map, (RoundRequest.restore("room:room-a:false:spot-b:map") as RoundRequest.Room).origin)
    }

    @Test fun bothActualMapLinksOpenTheNonDailyMapRound() {
        for (start in listOf(null, "spot-b")) {
            val request = MapLink.Round("room-a", start).request()
            assertEquals(RoundRequest.Room("room-a", start = start, origin = RoomRoundOrigin.Map), request)
            assertEquals(request, RoundRequest.restore(request.save()))
        }
    }
}
