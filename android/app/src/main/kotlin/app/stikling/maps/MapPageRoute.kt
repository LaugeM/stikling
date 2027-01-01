package app.stikling.maps

import app.stikling.core.maps.MapSubject
import app.stikling.round.RoomRoundOrigin
import app.stikling.round.RoundRequest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Destinations offered by the four maps. The activity owns their navigation. */
internal sealed interface MapLink {
    data class Home(val room:String?=null,val plant:String?=null,val cutting:String?=null):MapLink
    data object ArrangeHome:MapLink
    data class Room(val room:String,val subject:MapSubject?=null):MapLink
    data class Arrange(val room:String,val spot:String?=null):MapLink
    data class Place(val id:String?):MapLink
    data class Subject(val id:String,val cutting:Boolean):MapLink
    data class Round(val id: String, val start: String?) : MapLink {
        fun request() = RoundRequest.Room(id, start = start, origin = RoomRoundOrigin.Map)
    }
    data class Case(val id:String):MapLink
}

/** IDs, not collection records or translated text, are saved in the host's page stack. */
@Serializable
internal enum class MapPageKind { Home, HomeEdit, Room, RoomEdit }

@Serializable
internal data class MapParent(val kind: Kind, val id: String? = null, val subjectIsCutting: Boolean? = null) {
    @Serializable enum class Kind { More, Rooms, Home, HomeEdit, RoomMap, Place, Subject }
}

@Serializable
internal data class MapPageRoute(
    val kind: MapPageKind,
    val parent: MapParent,
    val place: String? = null,
    val subject: String? = null,
    val cutting: String? = null,
    val spot: String? = null,
    // Older Room entries used an untyped subject id. Home still uses the two separate web query fields.
    val roomSubject: MapSubject? = null,
) {
    fun page() = "map:" + Json.encodeToString(this)

    /** The auto-forward for a single room is replacement, not a second page to go back through. */
    fun next(link: MapLink, replacing: Boolean = false): String {
        val from = if (replacing) parent else when (kind) {
            MapPageKind.Home -> MapParent(MapParent.Kind.Home)
            MapPageKind.HomeEdit -> MapParent(MapParent.Kind.HomeEdit)
            else -> MapParent(MapParent.Kind.RoomMap, place)
        }
        return when (link) {
            is MapLink.Home -> MapPageRoute(MapPageKind.Home, from, link.room, link.plant, link.cutting).page()
            MapLink.ArrangeHome -> MapPageRoute(MapPageKind.HomeEdit, from).page()
            is MapLink.Room -> MapPageRoute(MapPageKind.Room, from, link.room, roomSubject = link.subject).page()
            is MapLink.Arrange -> MapPageRoute(MapPageKind.RoomEdit, from, place = link.room, spot = link.spot).page()
            is MapLink.Place -> link.id?.let { "room:$it" } ?: "rooms:"
            is MapLink.Subject -> (if (link.cutting) "propagation:" else "plant:") + link.id
            is MapLink.Case -> "mapcase:${link.id}"
            is MapLink.Round -> error("The round is opened by the activity")
        }
    }

    companion object {
        fun read(page: String): MapPageRoute = Json.decodeFromString(page.substringAfter(':'))
        fun forPlace(id: String) = MapPageRoute(MapPageKind.Room, MapParent(MapParent.Kind.Place, id), place = id).page()
        fun forSubject(place: String, id: String, cutting: Boolean) =
            MapPageRoute(MapPageKind.Room, MapParent(MapParent.Kind.Subject, id, cutting),
                place = place, roomSubject = MapSubject(id, cutting)).page()
    }
}
