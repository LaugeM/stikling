package app.stikling.core.maps

import app.stikling.core.rooms.RoomMapItem
import kotlinx.serialization.Serializable

/** Plant and propagation ids come from different stores. This is a read/navigation key, not a stored record. */
@Serializable
data class MapSubject(val id: String, val cutting: Boolean) {
    fun matches(item: RoomMapItem) = item.id == id && item.cutting == cutting
}

val RoomMapItem.subjectKey get() = MapSubject(id, cutting)

/** One figure on one surface: the place is the room on the home drawing, the spot (or floor) in a room. */
data class MapHit(val place: String, val subject: MapSubject? = null)
