package app.stikling.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RawRecord

/**
 * The same record with every field name spelled another way, at every depth. The web reads it as it read the record, so
 * a rule that answers differently here reads a field by its exact name. `id` stays, `updatedAt` stays since sync reads
 * it by that name, and so does a name that is itself an id, like a field's in `ownFields`.
 */
internal fun JsonElement.respelled(): JsonElement = when (this) {
    is JsonObject -> JsonObject(entries.associate { (name, value) -> respell(name) to value.respelled() })
    is JsonArray -> JsonArray(map { it.respelled() })
    else -> this
}

/**
 * The same record with every field under both its name and another spelling, holding the same value, at every depth.
 * The web and sync read it alike, so a rule that answers differently here reads a copy that was changed under only one
 * of the two. [otherFirst] puts the other spelling before the name.
 */
internal fun JsonElement.doubled(otherFirst: Boolean): JsonElement = when (this) {
    is JsonObject -> JsonObject(buildMap {
        for ((name, value) in this@doubled) {
            val spellings = listOf(name, respell(name))
            for (spelling in if (otherFirst) spellings.reversed() else spellings) put(spelling, value.doubled(otherFirst))
        }
    })
    is JsonArray -> JsonArray(map { it.doubled(otherFirst) })
    else -> this
}

/** A vector's collection, one list of records to a kind, with every record respelled. */
internal fun JsonObject.respelledRows(): JsonObject = JsonObject(mapValues { (_, rows) -> rows.respelled() })

private fun respell(name: String) = if (kept(name)) name else name.replaceFirstChar { it.uppercaseChar() }

private fun kept(name: String) = name == "id" || name == "updatedAt" || name.length == 36 && name[8] == '-'

/** What the web makes of stored JSON: one field to a name, in whatever spelling, and the last one counts. */
internal fun JsonElement.asTheWebReads(): JsonElement = when (this) {
    is JsonObject -> JsonObject(buildMap {
        for ((name, value) in this@asTheWebReads)
            put(if (kept(name)) name else name.replaceFirstChar { it.lowercaseChar() }, value.asTheWebReads())
    })
    is JsonArray -> JsonArray(map { it.asTheWebReads() })
    else -> this
}

/** A stored record as a vector has it, or with every field name spelled another way. */
internal fun storedRecord(space: RecordSpace, kind: String, json: String, respelled: Boolean): RawRecord =
    RawRecord.read(space, kind, if (respelled) Json.parseToJsonElement(json).respelled().toString() else json)

/** What is saved on a respelled record is compared as the web reads it, and otherwise as it is. */
internal fun JsonElement.readAs(respelled: Boolean): JsonElement = if (respelled) asTheWebReads() else this
