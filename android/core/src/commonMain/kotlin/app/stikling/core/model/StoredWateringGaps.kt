package app.stikling.core.model

import kotlinx.serialization.json.*

/** StoredJson.WithoutNulls: old null lists are empty; null members are not stretches. Keep every other value. */
internal fun storedWateringGaps(raw: JsonElement?): JsonArray {
    if (raw == null || raw == JsonNull) return JsonArray(emptyList())
    val array = raw.jsonArray // a different type is still unreadable
    return if (JsonNull in array) JsonArray(array.filterNot { it == JsonNull }) else array
}

@PublishedApi
internal fun JsonObject.withStoredWateringGaps(): JsonObject {
    val raw = get("notLogged") ?: return this
    val list = storedWateringGaps(raw)
    return if (list === raw) this else JsonObject(this + ("notLogged" to list))
}
