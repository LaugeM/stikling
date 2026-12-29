package app.stikling.core.imports

import app.stikling.core.measurements.idAt
import app.stikling.core.model.Place
import app.stikling.core.model.RecordReader
import app.stikling.core.today.Places
import kotlinx.datetime.TimeZone
import app.stikling.core.storage.*
import kotlinx.serialization.json.*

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
        return when (phase) {
            ImportPhase.Imported -> ImportRecovery.Imported
            ImportPhase.Undone -> ImportRecovery.Undone
            ImportPhase.Adding -> {
                // All imported subjects were new IDs in the one atomic transaction. A later
                // edit or tombstone is not evidence that the earlier import failed.
                val subjects = receipt.records.filter {
                    it.key.kind in setOf("plants", "propagations") && it.key.id in receipt.added &&
                        receipt.originals.containsKey(it.key) && receipt.originals[it.key] == null
                }
                when {
                    saved(receipt) -> ImportRecovery.Imported
                    receipt.added.isNotEmpty() && subjects.size == receipt.added.size &&
                        subjects.all { current[it.key] != null } -> ImportRecovery.Imported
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
            val guardedKinds = setOf("plants", "propagations", "ownFields", "careLogs", "places")
            if (!receipt.records.filter { it.key.kind in guardedKinds }
                    .all { current[it.key] == it }) return false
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
