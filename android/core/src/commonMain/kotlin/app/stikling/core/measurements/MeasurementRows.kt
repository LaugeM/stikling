package app.stikling.core.measurements

import app.stikling.core.plantform.formEpoch
import app.stikling.core.plantform.formStamp
import app.stikling.core.plantform.formUpdated
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*
import kotlin.time.Instant

internal const val EMPTY = "00000000-0000-0000-0000-000000000000"
internal fun id(text: String): String = requireNotNull(guid(text)?.takeIf { it != EMPTY })
// System.Text.Json's web defaults bind known names without regard to case; the last match wins.
internal fun JsonObject.webField(name: String): JsonElement? = entries.lastOrNull { it.key.equals(name, ignoreCase = true) }?.value
internal fun JsonObject.text(name: String): String? = webField(name)?.takeUnless { it == JsonNull }?.let {
    requireNotNull(it.string) { "Cannot read $name." }
}
internal fun JsonObject.bool(name: String): Boolean? = webField(name)?.takeUnless { it == JsonNull }?.let {
    val p = it as? JsonPrimitive
    requireNotNull(p?.takeUnless { v -> v.isString }?.booleanOrNull) { "Cannot read $name." }
}
internal fun JsonObject.idAt(name: String): String? = text(name)?.let { requireNotNull(guid(it)) }
internal fun JsonObject.instant(name: String, c: WriteContext): Instant {
    if (webField(name) == null) return formEpoch
    return requireNotNull(timestamp(text(name), c.zone)) { "Cannot read $name." }
}
internal fun RawRecord.live(c: WriteContext): Boolean =
    data.text("deletedAt")?.let { requireNotNull(timestamp(it, c.zone)); false } ?: true

internal fun authorize(c: WriteContext, role: CollectionRole, kind: String) {
    require(c.space.owner == RecordOwner.Collection && HelperSync.maySend(kind, "{}", c.createdBy.orEmpty(), role)) {
        "This role cannot change measurements in this collection."
    }
}

internal fun List<RawRecord>.scoped(c: WriteContext, kind: String): List<RawRecord> = also { rows ->
    require(rows.all { it.key.space == c.space && it.key.kind == kind } && rows.map { it.key.id }.distinct().size == rows.size) {
        "The records must belong to this collection and kind and have distinct ids."
    }
}

internal fun makeRecord(kind: String, body: JsonObjectBuilder.() -> Unit, key: String, c: WriteContext): RecordWrite.New {
    val wire = buildJsonObject {
        body()
        put("id", id(key))
        put("createdAt", formStamp(c.now)); put("updatedAt", formStamp(c.now)); put("deletedAt", JsonNull)
    }
    return RecordWrite.New(RawRecord.read(c.space, kind, wire.toString()))
}

internal fun edit(row: RawRecord, fields: JsonObject, c: WriteContext, firstSave: Boolean = true, deleting: Boolean = false): RecordWrite.Edit {
    val old = row.data
    old.instant("updatedAt", c)
    val next = formUpdated(old.text("updatedAt"), c)
    val changes = buildMap<String, JsonElement> {
        for ((key, value) in fields) if (value != (old.webField(key) ?: JsonNull)) put(key, value)
        if (firstSave && old.instant("createdAt", c) == formEpoch) put("createdAt", JsonPrimitive(formStamp(c.now)))
        put("updatedAt", JsonPrimitive(next))
        if (deleting) put("deletedAt", JsonPrimitive(next))
    }
    return RecordWrite.Edit(row.key, buildList {
        for ((key, value) in changes) {
            val names = old.keys.filter { it.equals(key, ignoreCase = true) }
            for (shadowed in names.dropLast(1)) add(JsonEdit.Remove(listOf(JsonStep.Field(shadowed))))
            add(JsonEdit.Set(listOf(JsonStep.Field(names.lastOrNull() ?: key)), value))
        }
    })
}

/**
 * The fields that bring back a row deleted elsewhere while its form was open, as the web does by saving
 * its whole copy. The deletion can have stripped the row to its id and dates, so every field comes from
 * [opened], the row as the form loaded it, with [changed] on top.
 */
internal fun restored(opened: JsonObject, changed: Map<String, JsonElement>): JsonObject {
    val replaced = changed.keys.map { it.lowercase() }.toSet() + setOf("id", "updatedat", "deletedat")
    return JsonObject(opened.filterKeys { it.lowercase() !in replaced } + changed + ("deletedAt" to JsonNull))
}

/** [edit] drops older spellings of a field. Sync reads two by their exact names, so those stay. */
internal fun RecordWrite.Edit.keepingSyncNames(): RecordWrite.Edit {
    val sets = edits.filterIsInstance<JsonEdit.Set>()
    return RecordWrite.Edit(key, edits.map { change ->
        val name = (change.path.single() as JsonStep.Field).name
        if (change !is JsonEdit.Remove || (name != "updatedAt" && name != "deletedAt")) change
        else JsonEdit.Set(change.path,
            sets.first { (it.path.single() as JsonStep.Field).name.equals(name, ignoreCase = true) }.value)
    })
}

internal fun remove(row: RawRecord, c: WriteContext) = edit(row, JsonObject(emptyMap()), c, firstSave = false, deleting = true)
