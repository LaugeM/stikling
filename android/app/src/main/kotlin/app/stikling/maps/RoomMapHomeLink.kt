package app.stikling.maps

import app.stikling.core.maps.MapFocus
import app.stikling.core.maps.MapHit
import app.stikling.core.maps.MapSubject
import app.stikling.core.rooms.MapBook
import app.stikling.core.rooms.MapPlace
import app.stikling.core.rooms.RoomMapItem

/** Only for an older saved navigation stack with no type; never guess between records on the same spot. */
internal fun MapBook.legacyOpeningItem(openingRoom: MapPlace, id: String?): RoomMapItem? {
    if (id == null) return null
    val matches = items.filter { it.id == id }
    return matches.singleOrNull() ?: matches.singleOrNull { room(it.at)?.id == openingRoom.id }
}

/** Whole home follows the typed opening profile, never a later tap on the drawing. */
internal fun MapBook.wholeHomeFrom(room: MapPlace, opening: MapSubject?, focus: MapFocus): MapLink.Home? {
    if (focus.zoomed || focus.moving != null || room.left || rooms.count { !it.left } < 2) return null
    return if (opening?.cutting == true) MapLink.Home(room.id, cutting = opening.id)
    else MapLink.Home(room.id, plant = opening?.id)
}

internal fun homeOpening(plant: String?, cutting: String?): MapSubject? = when {
    plant != null -> MapSubject(plant, false)
    cutting != null -> MapSubject(cutting, true)
    else -> null
}

internal fun MapBook.homeSubject(plant: String?, cutting: String?): RoomMapItem? =
    homeOpening(plant, cutting)?.let { opening -> items.firstOrNull(opening::matches) }

/** The room belongs to the figure that was hit. Tapping the floor may retain its opening profile. */
internal fun MapHit.roomLink(floorSubject: MapSubject? = null) = MapLink.Room(place, subject ?: floorSubject)
