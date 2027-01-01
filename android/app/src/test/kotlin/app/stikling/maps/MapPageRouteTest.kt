package app.stikling.maps

import app.stikling.core.maps.MapSubject
import org.junit.Assert.*
import org.junit.Test

class MapPageRouteTest {
    @Test fun childAndReplacementKeepDifferentParents() {
        val home = MapPageRoute(MapPageKind.Home, MapParent(MapParent.Kind.More))
        val room = MapLink.Room("room-a", MapSubject("plant-a", false))
        val pushed = MapPageRoute.read(home.next(room))
        val replaced = MapPageRoute.read(home.next(room, replacing = true))
        assertEquals(MapParent(MapParent.Kind.Home), pushed.parent)
        assertEquals(home.parent, replaced.parent)
        assertEquals(MapSubject("plant-a", false), pushed.roomSubject)
        assertEquals("room-a", pushed.place)
    }

    @Test fun roomAndSpotEditorsKeepTheExactPlaceAndOrigin() {
        val spot = MapPageRoute.read(MapPageRoute.forPlace("spot-a"))
        assertEquals(MapParent(MapParent.Kind.Place, "spot-a"), spot.parent)
        val edit = MapPageRoute.read(spot.next(MapLink.Arrange("room-a", "spot-a")))
        assertEquals(MapPageKind.RoomEdit, edit.kind)
        assertEquals("room-a", edit.place)
        assertEquals("spot-a", edit.spot)
        assertEquals(MapParent(MapParent.Kind.RoomMap, "spot-a"), edit.parent)
        val homeEdit = MapPageRoute(MapPageKind.HomeEdit, MapParent(MapParent.Kind.Rooms))
        assertEquals(MapParent(MapParent.Kind.HomeEdit), MapPageRoute.read(homeEdit.next(MapLink.Arrange("room-b"))).parent)
    }

    @Test fun cuttingRemainsSelectedAcrossTheHomeMapAndCanOpenItsOriginalProfile() {
        val room = MapPageRoute.read(MapPageRoute.forSubject("spot-a", "cutting-b", cutting = true))
        val home = MapPageRoute.read(room.next(MapLink.Home("room-a", cutting = "cutting-b")))
        assertEquals(MapParent(MapParent.Kind.Subject, "cutting-b", true), room.parent)
        assertEquals("cutting-b", home.cutting)
        assertNull(home.subject)
        assertEquals("propagation:cutting-b", home.next(MapLink.Subject("cutting-b", true)))
        assertEquals("plant:plant-b", home.next(MapLink.Subject("plant-b", false)))
        assertEquals("room:spot-a", home.next(MapLink.Place("spot-a")))
        assertEquals("rooms:", home.next(MapLink.Place(null)))
        assertEquals("mapcase:case-c", home.next(MapLink.Case("case-c")))
    }
}
