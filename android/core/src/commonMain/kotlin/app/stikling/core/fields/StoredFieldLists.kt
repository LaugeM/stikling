package app.stikling.core.fields

import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import kotlinx.serialization.json.*

/** StoredJson.WithoutNulls: a null list means no choices; null entries do not create a choice. */
internal fun JsonObject.storedChoices(): List<String> {
    val value = webField("choices")?.takeUnless { it == JsonNull } ?: return emptyList()
    require(value is JsonArray)
    return value.filterNot { it == JsonNull }.map {
        require(it is JsonPrimitive && it.isString)
        it.content
    }
}

internal fun JsonObject.rawFieldTable(): JsonObject {
    val value = webField("ownFields")?.takeUnless { it == JsonNull } ?: return JsonObject(emptyMap())
    return requireNotNull(value as? JsonObject) { "The plant's field values cannot be read." }
}

/** A stored Dictionary<Guid,string>: a later spelling wins; null removes that key, never a different field. */
internal fun JsonObject.storedFieldValues(needed: Set<String>? = null): Map<String, String> = buildMap {
    for ((spelling, value) in rawFieldTable()) {
        val id = requireNotNull(guid(spelling))
        if (needed != null && id !in needed) continue
        if (value == JsonNull) remove(id) else {
            require(value is JsonPrimitive && value.isString)
            put(id, value.content)
        }
    }
}
