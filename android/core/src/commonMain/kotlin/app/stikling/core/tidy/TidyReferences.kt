package app.stikling.core.tidy

import app.stikling.core.names.cleanTag
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isWebField
import app.stikling.core.sync.guid
import kotlinx.serialization.json.*

/** Check each typed binding in source order. The last spelling wins only if all were readable. */
private inline fun JsonObject.eachBinding(name: String, read: (JsonElement) -> Unit) {
    for ((field, value) in this) if (field.isWebField(name)) read(value)
}

private fun JsonElement.asGuidOrNull(): String? {
    if (this == JsonNull) return null
    require(this is JsonPrimitive && isString) { "A record reference must be a GUID string." }
    return requireNotNull(guid(content)) { "Invalid record reference." }
}

/** Plant.Tags has a C# setter: an explicit null, just like an omitted field, means no tags. */
internal fun JsonObject.tidyTags(): List<String> {
    var last: List<String> = emptyList()
    eachBinding("tags") { value ->
        last = if (value == JsonNull) emptyList() else requireNotNull(value as? JsonArray).mapNotNull { item ->
            if (item == JsonNull) null else {
                require(item is JsonPrimitive && item.isString) { "A tag must be text." }
                cleanTag(item.content)
            }
        }
    }
    return last
}

/**
 * The web deserializes records before deciding which to show or delete. A later null must not
 * hide a bad GUID from a previous spelling, even in a dose or a superseded list of doses. Never
 * normalize stored rows here: the ordinary last-value readers may run after this read-only pass.
 */
internal fun RawRecord.checkTidyReferences() {
    data.eachBinding("id") { require(it.asGuidOrNull() == key.id) { "Ambiguous record identity." } }
    fun references(vararg fields: String) {
        for (field in fields) data.eachBinding(field) { it.asGuidOrNull() }
    }
    when (key.kind) {
        "plants" -> { references("soilMixId", "placeId", "pottedWithPlantId", "parentPlantId"); data.tidyTags() }
        "propagations" -> references("soilMixId", "placeId", "parentPlantId")
        "places" -> references("roomId", "mergedIntoId")
        "photos" -> data.eachBinding("subjectId") { requireNotNull(it.asGuidOrNull()) }
        "supplies" -> references("productId")
        "careLogs", "propagationCareLogs", "feeds" -> data.eachBinding("products") { value ->
            // The typed list can contain null and can be superseded. The effective list must still
            // be usable for a live record; the ordinary report/removal code enforces that separately.
            if (value != JsonNull) for (item in requireNotNull(value as? JsonArray)) {
                if (item != JsonNull) requireNotNull(item as? JsonObject).eachBinding("productId") { it.asGuidOrNull() }
            }
        }
    }
}
