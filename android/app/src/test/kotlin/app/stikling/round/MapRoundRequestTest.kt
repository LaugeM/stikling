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
        val original = RoundRequest.Room("room-a", fromMap = true)
        val restored = RoundRequest.restore(original.save()) as RoundRequest.Room
        assertEquals(original, restored)
        assertNull(restored.startSpot(places))
        assertEquals("Kitchen", restored.mapBackName(places))
        assertEquals(false, restored.daily)
    }

    @Test fun spotMapRoundRetainsItsOriginAndFullNameAfterRestoration() {
        val original = RoundRequest.Room("room-a", start = "spot-b", fromMap = true)
        val restored = RoundRequest.restore(original.save()) as RoundRequest.Room
        assertEquals(original, restored)
        assertEquals("spot-b", restored.startSpot(places))
        assertEquals("Kitchen / Windowsill", restored.mapBackName(places))
    }

    @Test fun anInvalidOrGoneSpotDoesNotNameAnotherRoomAndFallsBackToTheOriginalRoom() {
        for (start in listOf("room-a", "spot-d", "missing", null)) {
            val request = RoundRequest.Room("room-a", start = start, fromMap = true)
            assertNull(request.startSpot(places))
            assertEquals("Kitchen", request.mapBackName(places))
        }
        assertNull(RoundRequest.Room("missing", start = "spot-b", fromMap = true).mapBackName(places))
    }

    @Test fun allTodayRequestsRetainTheirOwnOriginAndDailySemantics() {
        for (request in listOf(RoundRequest.Due, RoundRequest.Next, RoundRequest.Back)) {
            assertEquals(request, RoundRequest.restore(request.save()))
        }
        val daily = RoundRequest.restore("room:room-a:true") as RoundRequest.Room
        assertEquals(false, daily.fromMap)
        assertEquals(true, daily.daily)
        assertEquals("room:room-a:true", daily.save())
        assertNull(daily.mapBackName(places))
        assertNull(RoundRequest.Room("room-a").mapBackName(places))
    }

    @Test fun bothActualMapLinksOpenTheNonDailyMapRound() {
        for (start in listOf(null, "spot-b")) {
            val request = MapLink.Round("room-a", start).request()
            assertEquals(RoundRequest.Room("room-a", start = start, fromMap = true), request)
            assertEquals(request, RoundRequest.restore(request.save()))
        }
    }
}
