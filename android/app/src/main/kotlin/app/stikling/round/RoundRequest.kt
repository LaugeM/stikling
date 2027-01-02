package app.stikling.round

import app.stikling.core.today.Places

/** Where Back goes; only kept in the activity’s saved navigation state. */
enum class RoomRoundOrigin { Other, Map, RoomPage, Plants }

/** Which cards to load when starting or reopening a round. */
sealed interface RoundRequest {
    data object Due : RoundRequest
    data object Next : RoundRequest
    data object Back : RoundRequest

    /**
     * [daily] comes from Today's round row, so finishing it puts that row off for the day.
     * [origin] is independent of [start]: a spot page is a round of just that spot, not a room starting there.
     */
    data class Room(
        val placeId: String, val daily: Boolean = false, val start: String? = null, val origin: RoomRoundOrigin = RoomRoundOrigin.Other,
    ) : RoundRequest {
        /** As on the web: only a live spot inside this room, never the room itself. */
        fun startSpot(places: Places): String? {
            val room = places.find(placeId) ?: return null
            return places.find(start)?.takeIf { it.id != room.id && places.roomOf(it.id)?.id == room.id }?.id
        }

        /** The named origin of the round, not whichever plant the round has advanced to. */
        fun backPlaceName(places: Places): String? =
            when (origin) {
                RoomRoundOrigin.Map -> places.nameOf(startSpot(places) ?: placeId)
                RoomRoundOrigin.RoomPage -> places.nameOf(placeId)
                RoomRoundOrigin.Other, RoomRoundOrigin.Plants -> null
            }?.takeIf { it.isNotBlank() }
    }

    /** A plain string, so the open round survives the activity being recreated. */
    fun save(): String = when (this) {
        Due -> "due"
        Next -> "next"
        Back -> "back"
        is Room -> "room:$placeId:$daily" + when (origin) {
            RoomRoundOrigin.RoomPage -> ":${start.orEmpty()}:page"
            RoomRoundOrigin.Plants -> ":${start.orEmpty()}:plants"
            RoomRoundOrigin.Map -> ":${start.orEmpty()}:map"
            RoomRoundOrigin.Other -> start?.let { ":$it" }.orEmpty()
        }
    }

    companion object {
        fun restore(text: String?): RoundRequest? = when {
            text == null -> null
            text == "due" -> Due
            text == "next" -> Next
            text == "back" -> Back
            text.startsWith("room:") -> text.split(':').let {
                Room(
                    it[1], it.getOrNull(2) == "true",
                    it.getOrNull(3)?.takeIf(String::isNotEmpty), origin = when (it.getOrNull(4)) {
                        "map" -> RoomRoundOrigin.Map
                        "page" -> RoomRoundOrigin.RoomPage
                        "plants" -> RoomRoundOrigin.Plants
                        else -> RoomRoundOrigin.Other
                    },
                )
            }
            else -> null
        }
    }
}
