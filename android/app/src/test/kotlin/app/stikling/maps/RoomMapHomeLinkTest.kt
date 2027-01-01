package app.stikling.maps

import app.stikling.core.maps.*
import app.stikling.core.rooms.MapBook
import app.stikling.core.rooms.MapPlace
import app.stikling.core.rooms.RoomMapItem
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

class RoomMapHomeLinkTest {
    private val hall = MapPlace("hall", "Hall", false, null, false, JsonObject(emptyMap()))
    private val kitchen = hall.copy(id = "kitchen", name = "Kitchen")
    private val shelf = hall.copy(id = "shelf", name = "Shelf", parent = hall.id)
    private val fern = RoomMapItem("fern", "Leaf", hall.id, false, "Plant")
    private val cutting = RoomMapItem("cutting", "Leaf", hall.id, true, "Glass")
    private val book = MapBook(listOf(hall, kitchen), listOf(shelf), listOf(fern, cutting), emptyMap())

    private fun profile(item: RoomMapItem) = MapPageRoute.read(MapPageRoute.forSubject(hall.id, item.id, item.cutting))

    private fun destination(openedFor: RoomMapItem, focus: MapFocus, latest: MapBook = book): MapPageRoute {
        val room = profile(openedFor)
        return MapPageRoute.read(room.next(requireNotNull(latest.wholeHomeFrom(hall, room.roomSubject, focus))))
    }

    @Test fun wholeRoomClearsTheCardButKeepsTheOpeningPlant() {
        val whole = MapFocus().pick(hall.id, fern.id, null, fern.cutting).whole()
        assertNull(whole.subject)
        val home = destination(fern, whole)
        assertEquals(MapPageKind.Home, home.kind)
        assertEquals(hall.id, home.place)
        assertEquals(fern.id, home.subject)
        assertNull(home.cutting)
    }

    @Test fun pickingAnotherPlantAndTurningDoesNotReplaceTheOpeningCutting() {
        val otherCard = MapFocus().pick(hall.id, fern.id, null, fern.cutting).rotate()
        assertEquals(fern, otherCard.selectedItem(book.items))
        val home = destination(cutting, otherCard)
        assertNull(home.subject)
        assertEquals(cutting.id, home.cutting)
        assertEquals(MapLink.Home(hall.id), book.wholeHomeFrom(hall, null, otherCard))
    }

    @Test fun aRefreshCanMoveTheOpeningPlantOrLeaveItUnplacedWithoutLosingIt() {
        for (nowAt in listOf(kitchen.id, null)) {
            val latest = book.copy(items = listOf(fern.copy(at = nowAt), cutting))
            val home = destination(fern, MapFocus(), latest)
            assertEquals(fern.copy(at = nowAt), latest.homeSubject(home.subject, home.cutting))
        }
        val withoutFern = book.copy(items = listOf(cutting))
        val missing = destination(fern, MapFocus(), withoutFern)
        assertNull(withoutFern.homeSubject(missing.subject, missing.cutting))
    }

    @Test fun aSameIdCuttingInAnotherRoomCannotReplaceTheOpeningPlant() {
        val ivy = cutting.copy(id = fern.id, at = kitchen.id)
        val both = book.copy(items = listOf(ivy, fern))
        val home = destination(fern, MapFocus(), both)
        assertEquals(fern, both.homeSubject(home.subject, home.cutting))
        assertEquals(ivy, both.homeSubject(null, ivy.id))
        assertNull(both.copy(items = listOf(ivy)).homeSubject(home.subject, home.cutting))
    }

    @Test fun cuttingProfileAndReturnOpenTheCuttingWhenAPlantSharesItsIdAndShelf() {
        val plant = fern.copy(at = shelf.id)
        val ivy = cutting.copy(id = plant.id, at = shelf.id)
        val both = book.copy(items = listOf(plant, ivy))
        for (original in listOf(ivy, plant)) {
            val room = profile(original)
            val picked = MapFocus().pick(shelf.id, original.id, null, room.roomSubject!!.cutting)
            assertEquals(original, picked.selectedItem(both.items))
            val home = destination(original, picked.whole(), both)
            val marked = requireNotNull(both.homeSubject(home.subject, home.cutting))
            assertEquals(original, marked)
            val reopened = MapPageRoute.read(home.next(MapLink.Room(hall.id, marked.subjectKey)))
            assertEquals(original.subjectKey, reopened.roomSubject)
            val card = requireNotNull(MapFocus().pick(shelf.id, original.id, null, reopened.roomSubject!!.cutting)
                .selectedItem(both.items))
            assertEquals((if (original.cutting) "propagation:" else "plant:") + original.id,
                reopened.next(MapLink.Subject(card.id, card.cutting)))
        }
    }

    @Test fun graphicHitOnHallCuttingDoesNotOpenKitchenPlantWithSameId() {
        val mint = fern.copy(at = kitchen.id)
        val ivy = cutting.copy(id = mint.id, at = hall.id)
        val both = book.copy(items = listOf(mint, ivy))
        val arranged = both.home()
        val projected = projectMap(homeTiles(both, arranged, ivy.id, ivy.cutting),
            arranged.maxOf { it.box.x + it.box.width }, arranged.maxOf { it.box.y + it.box.depth },
            .5, MapView.Flat, 0, 800f, 600f)
        val marker = MapHit(hall.id, ivy.subjectKey)
        assertEquals(1, projected.faces.count { it.hit == marker })
        for ((room, item) in listOf(hall to ivy, kitchen to mint)) {
            val polygon = projected.faces.single { it.dot && it.group == (if (item.cutting) 1 else 0) }
            val hit = requireNotNull(projected.hitAt(polygon.points.map { it.x }.average().toFloat(),
                polygon.points.map { it.y }.average().toFloat()))
            assertEquals(MapLink.Room(room.id, item.subjectKey), hit.roomLink(ivy.subjectKey))
            assertEquals(room == hall, hit == marker)
        }
    }

    @Test fun oldSavedUntypedRoutesStillReadAndDoNotGuessBetweenTwoOccupants() {
        val old = MapPageRoute.read("""map:{"kind":"Room","parent":{"kind":"Subject","id":"fern"},"place":"hall","subject":"fern"}""")
        assertNull(old.roomSubject)
        assertEquals(fern, book.legacyOpeningItem(hall, old.subject))
        val ambiguous = book.copy(items = listOf(fern, cutting.copy(id = fern.id)))
        assertNull(ambiguous.legacyOpeningItem(hall, old.subject))
        assertNull(MapFocus().pick(hall.id, fern.id, null).selectedItem(ambiguous.items))
    }

    @Test fun wholeHomeIsOnlyOfferedFromAnUnzoomedCurrentRoomWhenThereIsAnother() {
        val zoomed = MapFocus().pick(hall.id, fern.id, null, fern.cutting)
        assertNull(book.wholeHomeFrom(hall, fern.subjectKey, zoomed))
        assertNull(book.wholeHomeFrom(hall, fern.subjectKey, zoomed.startMove()))
        assertNull(book.wholeHomeFrom(hall.copy(left = true), fern.subjectKey, MapFocus()))
        val oneCurrentRoom = book.copy(rooms = listOf(hall, kitchen.copy(left = true)))
        assertNull(oneCurrentRoom.wholeHomeFrom(hall, fern.subjectKey, MapFocus()))
    }
}
