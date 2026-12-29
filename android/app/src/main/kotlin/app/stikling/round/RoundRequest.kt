package app.stikling.round

import app.stikling.core.today.Places

/** Which cards to load when starting or reopening a round. */
sealed interface RoundRequest {
    data object Due : RoundRequest
    data object Next : RoundRequest
    data object Back : RoundRequest

    /**
     * [daily] comes from Today's round row, so finishing it puts that row off for the day.
     * [fromMap] is independent of [start]: the whole-room button also returns to the map.
     */
    data class Room(
        val placeId: String, val daily: Boolean = false, val start: String? = null, val fromMap: Boolean = false,
    ) : RoundRequest {
        /** As on the web: only a live spot inside this room, never the room itself. */
        fun startSpot(places: Places): String? {
            val room = places.find(placeId) ?: return null
            return places.find(start)?.takeIf { it.id != room.id && places.roomOf(it.id)?.id == room.id }?.id
        }

        /** The named origin of the map round, not whichever plant the round has advanced to. */
        fun mapBackName(places: Places): String? =
            if (fromMap) places.nameOf(startSpot(places) ?: placeId)?.takeIf { it.isNotBlank() } else null
    }

    /** A plain string, so the open round survives the activity being recreated. */
    fun save(): String = when (this) {
        Due -> "due"
        Next -> "next"
        Back -> "back"
        is Room -> "room:$placeId:$daily" + when {
            fromMap -> ":${start.orEmpty()}:map"
            start != null -> ":$start"
            else -> ""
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
                    it.getOrNull(3)?.takeIf(String::isNotEmpty), fromMap = it.getOrNull(4) == "map",
                )
            }
            else -> null
        }
    }
}
