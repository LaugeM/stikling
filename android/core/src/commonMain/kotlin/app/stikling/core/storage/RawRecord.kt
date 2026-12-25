package app.stikling.core.storage

import app.stikling.core.model.DotNetText
import app.stikling.core.sync.guid
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Exact JSON names used by sync, helper checks and the server's sharing queries.
private val exactFields = listOf("createdAt", "createdBy", "kind", "mergedIntoId", "subjectId", "parentPlantId", "fromPropagationId")

enum class RecordOwner { Collection, Person }

/** An opaque, stable collection or person identifier supplied by the caller. */
data class RecordSpace(val owner: RecordOwner, val id: String) {
    init {
        require(id.isNotBlank()) { "A record space needs an id." }
    }

    // The same in every process, since Compose names a page's saved state from it. An enum's own hash is not.
    override fun hashCode(): Int = owner.ordinal * 31 + id.hashCode()
}

/** Kind is the case-sensitive wire name, including kinds this app doesn't recognise. */
data class RecordKey(val space: RecordSpace, val kind: String, val id: String) {
    init {
        require(kind.isNotBlank()) { "A record key needs a kind." }
        require(recordId(id) == id) { "A record key needs a canonical, nonempty id." }
    }
}

private const val EMPTY_ID = "00000000-0000-0000-0000-000000000000"

private fun recordId(value: String): String? =
    guid(value)?.takeIf { it != EMPTY_ID }

/**
 * A raw snapshot, not a decoded model. Unedited JSON is kept verbatim. [data] is the same JSON
 * parsed, kept from when the record was read unless it is [textOnly]. An edit copies the touched
 * path instead of reflecting a typed model back into JSON. This keeps fields the current client doesn't understand.
 */
class RawRecord private constructor(val key: RecordKey, val json: String, private val parsed: JsonObject?) {
    val data: JsonObject get() = parsed ?: Json.parseToJsonElement(json) as JsonObject

    /** The same record without its parsed JSON, which takes several times the room, for holding a whole collection. */
    internal fun textOnly(): RawRecord = if (parsed == null) this else RawRecord(key, json, null)

    override fun equals(other: Any?): Boolean =
        this === other || other is RawRecord && key == other.key && json == other.json

    override fun hashCode(): Int = 31 * key.hashCode() + json.hashCode()

    override fun toString(): String = "RawRecord(key=$key)"

    fun edit(edits: List<JsonEdit>): RawRecord {
        if (edits.isEmpty()) return this

        val before = data
        val after = edits.fold(before) { root, edit ->
            require(edit.path.isNotEmpty() && edit.path.size <= 64 && edit.path.first() is JsonStep.Field) {
                "An edit needs a path from a record field and may have up to 64 segments."
            }
            require((edit.path.first() as JsonStep.Field).name != "id") { "An edit cannot change the record id." }
            editAt(root, edit, 0) as JsonObject
        }

        return if (before == after) this else read(key.space, key.kind, after.toString())
    }

    /**
     * Keep one spelling of each edited field so a large value is never copied into its aliases.
     * Sync reads the exact stamp names and the web reads the last spelling. Keep those clocks in step.
     */
    fun editToSave(edits: List<JsonEdit>): RawRecord {
        val written = edit(edits)
        val fields = written.data
        val stamps = listOf("updatedAt", "deletedAt")
        val touched = edits.filterNot { it is JsonEdit.Remove && it.path.size == 1 }
            .map { (it.path.first() as JsonStep.Field).name }
            .asReversed().distinctBy(DotNetText::ignoreCaseKey)
        val aliases = buildList {
            for (name in touched) {
                val value = fields[name] ?: continue
                // Android versions from before imported spellings were read only know the name the app writes
                val asWritten = name.replaceFirstChar(Char::lowercaseChar).takeIf { it.isWebField(name) }
                val keep = exactFields.firstOrNull { name.isWebField(it) } ?: asWritten?.takeIf { it in fields } ?: name
                if (keep != name) add(JsonEdit.Set(listOf(JsonStep.Field(keep)), value))
                val stamp = stamps.any { name.isWebField(it) }
                for (alias in fields.keys) {
                    if (alias == keep || !alias.isWebField(name)) continue
                    val path = listOf(JsonStep.Field(alias))
                    add(if (stamp) JsonEdit.Set(path, value) else JsonEdit.Remove(path))
                }
            }
            // Older saves duplicated the whole note. Only discard identical copies of known text.
            if (written !== this@RawRecord && key.kind in listOf("plants", "propagations") && touched.none { it.isWebField("notes") }) {
                val notes = fields.filterKeys { it.isWebField("notes") }
                val last = notes.keys.lastOrNull()
                if (notes.size > 1 && (notes[last] as? JsonPrimitive)?.isString == true && notes.values.all { it == notes[last] })
                    for (alias in notes.keys) if (alias != last) add(JsonEdit.Remove(listOf(JsonStep.Field(alias))))
            }
        }
        val edited = written.edit(aliases)
        if (edited === this) return this
        return edited.edit(stamps.flatMap { field ->
            val names = edited.data.keys.filter { it.isWebField(field) }
            if (names.all { it == field }) emptyList()
            else edited.data.setEdits(field, edited.data.getValue(names.last()))
        })
    }

    companion object {
        fun read(space: RecordSpace, kind: String, json: String): RawRecord {
            val data = Json.parseToJsonElement(json)
            require(data is JsonObject) { "A record must be a JSON object." }
            return read(space, kind, json, data)
        }

        /** For JSON that is parsed already. [data] must be what [json] says. */
        internal fun read(space: RecordSpace, kind: String, json: String, data: JsonObject): RawRecord {
            val id = (data["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::recordId)
            require(id != null) { "A record needs a nonempty GUID id." }
            return RawRecord(RecordKey(space, kind, id), json, data)
        }
    }
}

/**
 * Reads [name] without regard to case, with the last spelling winning, matching System.Text.Json's
 * web defaults.
 */
fun JsonObject.webField(name: String): JsonElement? =
    entries.lastOrNull { it.key.isWebField(name) }?.value

/**
 * Deleted to the web, which reads the last spelling, and to sync, which reads the exact name. It decides what may be
 * left out or removed: when the two don't agree, the record counts as there.
 */
fun JsonObject.isDeletedToAll(): Boolean =
    this["deletedAt"].let { it != null && it != JsonNull } && webField("deletedAt").let { it != null && it != JsonNull }

/** Deleted to sync or to the web, when the two don't agree. */
fun JsonObject.isDeletedToOne(): Boolean =
    !isDeletedToAll() && listOf(this["deletedAt"], webField("deletedAt")).any { it != null && it != JsonNull }

/**
 * Deleted to sync and the server, which read the exact name, and not to the web, which reads the last spelling. The
 * record is shown here, and the server keeps it as deleted.
 */
fun JsonObject.isDeletedByNameOnly(): Boolean = this["deletedAt"].let { it != null && it != JsonNull } && !isDeletedToAll()

/**
 * Whether System.Text.Json reads this name as [name]. Kotlin also folds letters such as a dotless i or a long s
 * into ASCII, and a field spelled with one of those is another field to the web.
 */
internal fun String.isWebField(name: String): Boolean {
    if (this == name) return true
    if (!equals(name, ignoreCase = true)) return false
    return (all { it.code < 128 } && name.all { it.code < 128 }) || DotNetText.ignoreCaseKey(this) == DotNetText.ignoreCaseKey(name)
}

/**
 * Intermediate edits agree under every spelling. [RawRecord.editToSave] keeps one for ordinary fields
 * and keeps the sync dates in step.
 */
internal fun JsonObject.setEdits(field: String, value: JsonElement): List<JsonEdit> =
    (keys.filter { it.isWebField(field) } + field).distinct()
        .map { JsonEdit.Set(listOf(JsonStep.Field(it)), value) }

/**
 * Sets [field] in one spelling and removes the others. The name the app writes is kept when the record has it,
 * otherwise the spelling the web reads. The two sync dates are set in every spelling, since sync reads the exact name.
 */
internal fun JsonObject.setInOneSpelling(field: String, value: JsonElement): List<JsonEdit> {
    if (field == "updatedAt" || field == "deletedAt") return setEdits(field, value)
    val names = keys.filter { it.isWebField(field) }
    val keep = if (field in names) field else names.lastOrNull() ?: field
    return (names - keep).map { JsonEdit.Remove(listOf(JsonStep.Field(it))) } +
        JsonEdit.Set(listOf(JsonStep.Field(keep)), value)
}

/** A literal object member or a zero-based array index. Dots and slashes in names stay literal. */
sealed interface JsonStep {
    data class Field(val name: String) : JsonStep
    data class Element(val index: Int) : JsonStep
}

sealed interface JsonEdit {
    val path: List<JsonStep>

    /** Explicitly sets a field or existing array entry. A JSON null remains a present value. */
    data class Set(override val path: List<JsonStep>, val value: JsonElement) : JsonEdit

    /** Removes a field or array entry. Removing a missing leaf field is a no-op. */
    data class Remove(override val path: List<JsonStep>) : JsonEdit
}

private fun editAt(node: JsonElement, edit: JsonEdit, depth: Int): JsonElement {
    val last = depth == edit.path.lastIndex
    return when (val part = edit.path[depth]) {
        is JsonStep.Field -> {
            require(node is JsonObject) { "Expected an object at edit segment ${depth + 1}." }
            val next = node[part.name]
            val fields = node.toMutableMap()
            if (last) {
                when (edit) {
                    is JsonEdit.Set -> fields[part.name] = edit.value
                    is JsonEdit.Remove -> fields.remove(part.name)
                }
            } else {
                require(next != null) { "Missing parent field at edit segment ${depth + 1}." }
                fields[part.name] = editAt(next, edit, depth + 1)
            }
            JsonObject(fields)
        }
        is JsonStep.Element -> {
            require(node is JsonArray) { "Expected an array at edit segment ${depth + 1}." }
            require(part.index in node.indices) { "Array index out of bounds at edit segment ${depth + 1}." }
            val values = node.toMutableList()
            if (last) {
                when (edit) {
                    is JsonEdit.Set -> values[part.index] = edit.value
                    is JsonEdit.Remove -> values.removeAt(part.index)
                }
            } else {
                values[part.index] = editAt(values[part.index], edit, depth + 1)
            }
            JsonArray(values)
        }
    }
}
