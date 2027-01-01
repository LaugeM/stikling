package app.stikling.core.plants

import app.stikling.core.care.enumNumber
import app.stikling.core.model.LightLevel
import app.stikling.core.problems.LightFit
import kotlinx.serialization.json.JsonObject

/** The web profile displays even a future enum number; keep it only in this read-only projection. */
data class ProfileLightFacts(val stands: Int?, val likes: Int?) {
    val fit: LightFit? get() = when {
        stands == null || likes == null || stands == likes -> null
        stands < likes -> LightFit.Darker
        else -> LightFit.Brighter
    }
}

internal fun profileLightFacts(fields: JsonObject): ProfileLightFacts {
    fun number(name: String) = runCatching {
        fields.enumNumber(name, LightLevel.entries, null, nullable = true)
    }.getOrNull()
    return ProfileLightFacts(number("light"), number("likesLight"))
}
