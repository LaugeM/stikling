package app.stikling.core.problems

import app.stikling.core.plantform.PlaceFormResult
import app.stikling.core.plantform.PlaceFormWrites
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.Places
import app.stikling.core.today.WriteContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Text being typed on a case, distinct from an existing room or spot selected by id. */
@Serializable
data class CaseTypedPlace(val parent: String?, val room: String?, val spot: String?) {
    // The conflict question is about these names, not an id generated each time Save is pressed.
    val marker: String? get() = when {
        room != null && room.isBlank() -> null
        room != null || !spot.isNullOrBlank() -> "new-place:" + Json.encodeToString(this)
        else -> parent
    }

    /** Called only when the person's choice won the merge; no place is ever written on its own. */
    fun resolve(places: Places, role: CollectionRole, ctx: WriteContext): PlaceFormResult {
        if (room != null) {
            require(room.isNotBlank())
            val path = listOfNotNull(room, spot?.takeIf { it.isNotBlank() }).joinToString(" / ")
            return PlaceFormWrites.placeId(path, null, places, role, ctx)
        }
        val roomNow = requireNotNull(places.find(parent))
        require(roomNow.roomId == null && roomNow.leftOn == null)
        return if (!spot.isNullOrBlank()) PlaceFormWrites.addPlace(spot, roomNow.id, places, role, ctx)
        else PlaceFormResult(roomNow.id, true, emptyList())
    }

    fun label(places: Places): String = listOfNotNull(room ?: places.nameOf(parent), spot?.takeIf { it.isNotBlank() })
        .joinToString(" / ")
}

/** A new selection cannot silently target a removed room, an orphan spot or a former address.
 * find follows stored merge links, even when the selected id no longer names a live row itself. */
fun Places.currentCasePlace(id: String?): String? {
    val place = find(id) ?: return null
    if (place.isDeleted || place.leftOn != null) return null
    if (place.roomId != null) {
        val room = find(place.roomId) ?: return null
        if (room.isDeleted || room.leftOn != null || room.roomId != null) return null
    }
    return place.id
}
