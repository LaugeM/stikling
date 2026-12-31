package app.stikling.core.rooms

import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.placeFields
import app.stikling.core.storage.webField
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The side a window faces. Roof is a skylight or a roof window. */
enum class WindowDirection { North, East, South, West, Roof }

/** Hours of direct sun a place gets, as one of the light check's answers. */
enum class SunHours { None, UnderTwo, TwoToFour, OverFour }

/** How far a place is from its window, as one of the light check's answers. */
enum class WindowDistance { AtWindow, UnderOneMetre, OneToTwoMetres, OverTwoMetres }

/** How much stands between the window and the place, as one of the light check's answers. */
enum class Shade { Nothing, Some, Lots }

/** The light level the light check guesses, weakest first. */
enum class LightGuess { Low, Medium, BrightIndirect, DirectSun }

/**
 * The details a person sets on a room or spot, read from the stored record the way Core reads them. A name this
 * version doesn't know reads as not set, and is left in the record until that field is changed.
 */
data class PlaceDetails(
    val notes: String? = null,
    val windows: List<WindowDirection> = emptyList(),
    val sunHours: SunHours? = null,
    val fromWindow: WindowDistance? = null,
    val inTheWay: Shade? = null,
) {
    val answered get() = sunHours != null || fromWindow != null || inTheWay != null

    companion object {
        fun of(stored: JsonObject) = placeFields(stored).let { data -> PlaceDetails(
            notes = data["notes"].text(),
            windows = (data["windows"] as? JsonArray).orEmpty()
                .mapNotNull { element -> element.text()?.let { DotNetEnum.parse(it, WindowDirection.entries) } }
                .distinct(),
            sunHours = data["sunHours"].text()?.let { DotNetEnum.parse(it, SunHours.entries) },
            fromWindow = data["fromWindow"].text()?.let { DotNetEnum.parse(it, WindowDistance.entries) },
            inTheWay = data["inTheWay"].text()?.let { DotNetEnum.parse(it, Shade.entries) },
        ) }

        private fun JsonElement?.text() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}

/** The three original answers, including a spelling from a newer app, for a light-check form to edit. */
fun lightCheckFields(data: JsonObject) = JsonObject(
    listOf("sunHours", "fromWindow", "inTheWay").associateWith { data.webField(it) ?: JsonNull }
)

/** A note with only white space is no note, and the rest is trimmed. */
internal fun placeNote(text: String?) = text?.let(DotNetText::trim)?.ifEmpty { null }

/** `LightCheck.Guess`: a rough guess at the light of a place from the three answers. Null until all are answered. */
object LightChecks {
    fun guess(sun: SunHours?, distance: WindowDistance?, shade: Shade?): LightGuess? {
        if (sun == null || distance == null || shade == null) return null
        val level = when (sun) {
            SunHours.None -> LightGuess.Medium
            SunHours.UnderTwo, SunHours.TwoToFour -> LightGuess.BrightIndirect
            SunHours.OverFour -> LightGuess.DirectSun
        }
        val down = when (distance) {
            WindowDistance.OneToTwoMetres -> 1
            WindowDistance.OverTwoMetres -> 2
            else -> 0
        } + when (shade) {
            Shade.Some -> 1
            Shade.Lots -> 2
            Shade.Nothing -> 0
        }
        return LightGuess.entries[maxOf(0, level.ordinal - down)]
    }

    /** `LightText.CheckOf`: a place's own guess, or its room's. The flag says that it is the room's. */
    fun of(place: PlaceDetails, room: PlaceDetails?): Pair<LightGuess, Boolean>? {
        guess(place.sunHours, place.fromWindow, place.inTheWay)?.let { return it to false }
        val theirs = room?.let { guess(it.sunHours, it.fromWindow, it.inTheWay) } ?: return null
        return theirs to true
    }
}
