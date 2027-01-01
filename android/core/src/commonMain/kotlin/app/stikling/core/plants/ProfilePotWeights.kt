package app.stikling.core.plants

import app.stikling.core.care.CareKind
import app.stikling.core.storage.webField
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** A lifting reference, not a watering rule. Gram values are read only, in the plant’s own space. */
data class ProfilePotWeights(val dry: Int?, val watered: Int?, val beforeRepot: Boolean)

internal fun profilePotWeights(fields: JsonObject, diary: List<DiaryDay>): ProfilePotWeights? {
    fun grams(key: String) = (fields.webField(key) as? JsonPrimitive)?.intOrNull
    val dry = grams("dryWeightGrams")
    val watered = grams("wateredWeightGrams")
    if (dry == null && watered == null) return null
    val weighed = fields.day("weighedOn")
    // The existing diary already excludes deleted care and care of any other plant.
    val before = weighed != null && diary.any { day -> day.day > weighed &&
        day.entries.any { it is DiaryCare && it.kind == CareKind.Repotted }
    }
    return ProfilePotWeights(dry, watered, before)
}
