package app.stikling.core.model

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

private val plantLists = setOf("tags", "needsAHand", "notLogged")
private val listFields = plantLists + "goodMonths"

/** StoredJson skips null list entries, but does not ignore a malformed non-null entry. */
internal fun JsonElement.withoutNullItems(): JsonElement =
    if (this is JsonArray && JsonNull in this) JsonArray(filterNot { it == JsonNull }) else this

/** Read-only projection for collection lists. The raw record remains the base of any later edit. */
fun RecordReader.plantForList(data: JsonObject): Plant? {
    val fields = data.inAnyCase(listFields)
    var fixed: MutableMap<String, JsonElement>? = null
    for (name in listFields) {
        val value = fields[name] ?: continue
        val read = when {
            name in plantLists && value == JsonNull -> JsonArray(emptyList())
            name == "goodMonths" && value is JsonObject ->
                JsonObject(value.filterValues { it != JsonNull }.mapValues { it.value.withoutNullItems() })
            name in plantLists -> value.withoutNullItems()
            else -> value
        }
        if (read != value) {
            if (fixed == null) fixed = fields.toMutableMap()
            fixed[name] = read
        }
    }
    return decode<Plant>(fixed?.let(::JsonObject) ?: fields)
}
