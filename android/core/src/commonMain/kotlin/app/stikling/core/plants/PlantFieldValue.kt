package app.stikling.core.plants

import app.stikling.core.fields.FieldKind
import app.stikling.core.model.DotNetEnum
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.core.model.displayNameOrder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** A field definition and its value on the one plant being shown. No editor or network access is needed. */
data class PlantFieldValue(val name: String, val kind: FieldKind?, val stored: String, val isLink: Boolean)

/** A removed definition can still have a stored value on the plant. Never revive that row. */
internal suspend fun PlantReader.profileFieldValues(values: Map<String, String>, language: String): List<PlantFieldValue> {
    if (values.isEmpty()) return emptyList()
    val order = displayNameOrder(language)
    return store.list(space, RecordKinds.ownFields.name).mapNotNull { record ->
        val value = values[record.key.id]?.takeUnless(String::isBlank) ?: return@mapNotNull null
        val data = record.data
        if (data.isDeleted()) return@mapNotNull null
        val name = data.text("name") ?: return@mapNotNull null
        val storedKind = data.webField("kind")
        // Text is the default for an old definition without Kind; an unknown future kind is never a link.
        val kind = if (storedKind == null) FieldKind.Text
            else (storedKind as? JsonPrimitive)?.let { DotNetEnum.parse(it.content, FieldKind.entries) }
        val link = (data.webField("isLink") as? JsonPrimitive)?.let { !it.isString && it.booleanOrNull == true } == true
        PlantFieldValue(name, kind, value, kind == FieldKind.Text && link)
    }.sortedWith { a, b -> order.compare(a.name, b.name) }
}
