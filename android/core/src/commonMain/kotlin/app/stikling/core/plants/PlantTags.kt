package app.stikling.core.plants

import app.stikling.core.storage.webField
import app.stikling.core.sync.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/** Deleted as the search reads it, where the last spelling of `deletedAt` in the record counts. */
internal fun JsonObject.isDeletedForSearch(): Boolean = webField("deletedAt").let { it != null && it != JsonNull }

/**
 * The tags a stored plant is counted under. The search's count and the tag's page both come from this, so they can't
 * disagree: a gone plant and one living elsewhere count, a deleted one doesn't.
 */
internal fun countedTags(plant: JsonObject): List<String> =
    if (plant.isDeletedForSearch()) emptyList()
    else normalizeTags((plant.webField("tags") as? JsonArray)?.mapNotNull { it.string }.orEmpty())

/** `PlantTags.Normalize`: trimmed, single spaces, each tag once however it is capitalised. */
internal fun normalizeTags(tags: List<String>): List<String> {
    val seen = mutableSetOf<String>()
    val result = mutableListOf<String>()
    for (raw in tags) {
        val cleaned = raw.trim().split(' ').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
        if (cleaned.isEmpty()) continue
        if (seen.add(cleaned.lowercase())) result += cleaned
    }
    return result
}
