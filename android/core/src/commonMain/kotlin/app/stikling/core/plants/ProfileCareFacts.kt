package app.stikling.core.plants

import app.stikling.core.care.enumNumber
import app.stikling.core.plantform.HumidityName
import app.stikling.core.plantform.RestName
import app.stikling.core.plantform.SeasonName
import app.stikling.core.plantform.WaterNeedName
import kotlinx.serialization.json.JsonObject

/**
 * What a plant likes besides its light: the water and humidity it wants, the season it grows in and how it rests.
 * Read like the Likes line on the web page, where a value that is not set is left out. A number from a newer
 * version stays as it is, so it is shown rather than dropped.
 */
data class ProfileCareFacts(
    val water: Int? = null, val humidity: Int? = null, val season: Int? = null, val rest: Int? = null,
) {
    val any: Boolean get() = water != null || humidity != null || season != null || rest != null

    /** The rest is only said when the season rests, as on the form and the web page. */
    val restSaid: Int? get() = rest.takeIf { season == SeasonName.Summer.ordinal || season == SeasonName.Winter.ordinal }
}

internal fun profileCareFacts(fields: JsonObject): ProfileCareFacts {
    fun <T : Enum<T>> number(name: String, values: List<T>) = runCatching {
        fields.enumNumber(name, values, null, nullable = true)
    }.getOrNull()
    return ProfileCareFacts(
        water = number("likesWater", WaterNeedName.entries),
        humidity = number("likesHumidity", HumidityName.entries),
        season = number("growingSeason", SeasonName.entries),
        rest = number("restHow", RestName.entries),
    )
}
