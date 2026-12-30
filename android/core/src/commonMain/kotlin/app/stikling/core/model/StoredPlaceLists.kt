package app.stikling.core.model

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Keep merged links when resolving a room. Like StoredJson, read old nulls with their model defaults. */
fun RecordReader.placeForList(data: JsonObject): Place? {
    val fields = placeFields(data)
    val order = fields["roundOrder"]
    val clean = order?.withoutNullItems()
    var projected = if (clean != null && clean !== order)
        JsonObject(fields + ("roundOrder" to clean)) else fields
    if (fields["name"] == JsonNull)
        projected = JsonObject(projected + ("name" to JsonPrimitive("")))
    return decode<Place>(projected, keepMerges = true)
}
