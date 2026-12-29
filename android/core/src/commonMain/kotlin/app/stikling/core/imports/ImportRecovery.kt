package app.stikling.core.imports

import app.stikling.core.measurements.idAt
import app.stikling.core.sync.guid
import app.stikling.core.model.Place
import app.stikling.core.model.RecordReader
import app.stikling.core.today.Places
import kotlinx.datetime.TimeZone
import app.stikling.core.storage.*
import kotlinx.serialization.json.*

// Use the same ids when gathering related rows and when deciding whether undo is safe.
fun ImportChanges.undoTargetIds(): Set<String> = buildSet {
    addAll(added)
    for (row in records) {
        if (row.key.kind == "places" && originals.containsKey(row.key) && originals[row.key] == null)
            add(row.key.id)
    }
}

/** Old imports could reactivate a field that was deleted to just one reader. Such
 * a field, like a newly created one, may have gained unimported plant values. */
internal fun ImportChanges.removesFieldOnUndo(row: RawRecord): Boolean {
    if (row.key.kind != "ownFields" || row.isDeleted() || row.data.isDeletedToOne() || row.key !in originals) return false
    val before = originals[row.key]
    return before == null || before.isDeleted() || before.data.isDeletedToOne()
}

// A later entry may refer to a subject or place through a list or map in a newer client.
fun JsonElement.referencesUndoTarget(ids: Set<String>): Boolean = when (this) {
    is JsonObject -> any { (key, value) -> guid(key) in ids || value.referencesUndoTarget(ids) }
    is JsonArray -> any { it.referencesUndoTarget(ids) }
    is JsonPrimitive -> guid(content) in ids
}

/** Durable local intent and result, separate from the collection's atomic writes.
 * A pending intent is reconciled under the pull lock before another write may be offered. */
enum class ImportPhase { Adding, Imported, Undoing, Undone }
enum class ImportRecovery { NotWritten, Imported, Undone, UnknownAdd, UnknownUndo }

class ImportJournal(
    val receipt: ImportChanges,
    val phase: ImportPhase = ImportPhase.Adding,
    val reversal: ImportChanges? = null,
) {
    init { require(phase != ImportPhase.Undoing || reversal != null) }

    fun encode(): String = buildJsonObject {
        put("phase", phase.name)
        put("receipt", ImportReceipt.encode(receipt))
        reversal?.let { put("reversal", ImportReceipt.encode(it)) }
    }.toString()

    fun recover(records: List<RawRecord>): ImportRecovery {
        val current = records.associateBy { it.key }
        fun unchanged(change: ImportChanges) =
            change.records.all { current[it.key] == change.originals[it.key] }
        fun saved(change: ImportChanges) =
            change.records.all { current[it.key] == it }
        // Every added subject had a fresh id. A later edit or tombstone is evidence
        // of a completed import, but a completion receipt alone is not evidence that
        // the subjects still belong to this local store after a removal or reset.
        val subjects = receipt.records.filter {
            it.key.kind in setOf("plants", "propagations") && it.key.id in receipt.added &&
                receipt.originals.containsKey(it.key) && receipt.originals[it.key] == null
        }
        val subjectsPresent = receipt.added.isNotEmpty() && subjects.size == receipt.added.size &&
            subjects.all { current[it.key] != null }
        return when (phase) {
            ImportPhase.Imported -> if (subjectsPresent) ImportRecovery.Imported else ImportRecovery.UnknownAdd
            ImportPhase.Undone -> if (subjectsPresent) ImportRecovery.Undone else ImportRecovery.UnknownUndo
            ImportPhase.Adding -> {
                when {
                    saved(receipt) -> ImportRecovery.Imported
                    subjectsPresent -> ImportRecovery.Imported
                    unchanged(receipt) -> ImportRecovery.NotWritten
                    else -> ImportRecovery.UnknownAdd
                }
            }
            ImportPhase.Undoing -> {
                val undo = requireNotNull(reversal)
                when {
                    saved(undo) -> ImportRecovery.Undone
                    unchanged(undo) -> ImportRecovery.Imported
                    else -> ImportRecovery.UnknownUndo
                }
            }
        }
    }

    companion object {
        fun decode(space: RecordSpace, text: String): ImportJournal {
            val root = Json.parseToJsonElement(text).jsonObject
            // The first version stored only the pre-commit receipt.
            if ("phase" !in root) return ImportJournal(ImportReceipt.decode(space, text))
            return ImportJournal(
                ImportReceipt.decode(space, root.getValue("receipt").jsonPrimitive.content),
                ImportPhase.valueOf(root.getValue("phase").jsonPrimitive.content),
                root["reversal"]?.jsonPrimitive?.content?.let { ImportReceipt.decode(space, it) },
            )
        }

        /** Refuse the whole undo if a touched row changed or room removal could cascade into
         * a spot the import never created. This must use the current locked transaction read. */
        fun mayUndo(receipt: ImportChanges, records: List<RawRecord>, zone: TimeZone): Boolean = runCatching {
            val current = records.associateBy { it.key }
            val written = receipt.records.mapTo(mutableSetOf()) { it.key }
            val ids = receipt.undoTargetIds()
            if (receipt.records.any { current[it.key] != it }) return false
            if (records.any { it.key !in written && it.data.referencesUndoTarget(ids) }) return false
            // Undo removes newly created and reactivated field definitions. The
            // after-images alone do not prove that an unrelated plant has not
            // acquired a value in one of those definitions since the import.
            val removedFields = receipt.records.filter(receipt::removesFieldOnUndo).mapTo(mutableSetOf()) { it.key.id }
            if (removedFields.isNotEmpty()) {
                val importedPlants = receipt.records.filter {
                    it.key.kind == "plants" && receipt.originals.containsKey(it.key) &&
                        receipt.originals[it.key] == null
                }.mapTo(mutableSetOf()) { it.key }
                // Read every spelling conservatively, including inconsistent
                // deletion stamps and duplicate field-id casing. Fail closed if
                // the other plant's stored values cannot be read.
                for (other in records.filter {
                    it.key.kind == "plants" && it.key !in importedPlants && !it.data.isDeletedToAll()
                }) {
                    for ((name, value) in other.data) {
                        if (!name.isWebField("ownFields") || value == JsonNull) continue
                        require(value is JsonObject)
                        for ((id, item) in value) {
                            if (guid(id) in removedFields && item != JsonNull) {
                                require(item is JsonPrimitive && item.isString)
                                if (item.content.isNotEmpty()) return false
                            }
                        }
                    }
                }
            }
            val createdPlaces = receipt.records.filter {
                it.key.kind == "places" && receipt.originals.containsKey(it.key) && receipt.originals[it.key] == null
            }
            if (createdPlaces.isEmpty()) return true
            val createdKeys = createdPlaces.mapTo(mutableSetOf()) { it.key }
            val createdIds = createdKeys.mapTo(mutableSetOf()) { it.id }

            // Match PlaceWrites: keep merge tombstones and resolve their chains when
            // locating the live children of every room about to be removed.
            val models = records.filter { it.key.kind == "places" }.mapNotNull {
                RecordReader(zone).decode<Place>(it.data, keepMerges = true)
            }
            val places = Places(models)
            if (createdIds.any { places.find(it)?.id != it }) return false
            // A place merged into an imported room/spot after import isn't part of the receipt.
            if (models.any { it.id !in createdIds && places.find(it.id)?.id in createdIds }) return false
            val rooms = createdIds.filter { places.find(it)?.roomId == null }
            if (rooms.any { room -> places.spotsIn(room).any { it.id !in createdIds } }) return false

            // Retain the conservative direct guard for inconsistent deletion stamp aliases.
            records.none { it.key.kind == "places" && it.key !in createdKeys &&
                !it.data.isDeletedToAll() && it.data.idAt("roomId") in rooms }
        }.getOrDefault(false)
    }
}
