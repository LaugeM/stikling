package app.stikling.core.storage

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * Platform storage of raw records with their change list. Each write call is one
 * all-or-nothing transaction, and every record it is given must be in one space
 * (on the web each collection is its own IndexedDB database). No caller code runs
 * inside a transaction: decisions are made before, on what was read, and a write
 * that depends on what is stored checks it again itself.
 */
interface RecordStore {
    suspend fun find(key: RecordKey): RawRecord?

    /** The given space and kind only, tombstones included, in id order. */
    suspend fun list(space: RecordSpace, kind: String): List<RawRecord>

    /** Read, apply the edits, write, and put the record on the change list. Null when missing. */
    suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord?

    /** New records and restores (BackupMerge's toSave): write each and put it on the change list. */
    suspend fun saveLocal(records: List<RawRecord>)

    /** Pulled copies, each written only if the stored updatedAt text still equals
     *  expectedUpdatedAt (null: still missing). A written copy comes off the change list. */
    suspend fun saveFromServer(copies: List<ServerCopy>): Set<RecordKey>

    /** Up to max change-list entries after `after`, in key order, each with the record as it is now. */
    suspend fun pending(space: RecordSpace, kinds: Set<String>, max: Int, after: RecordKey?): List<PendingChange>

    /** Take sent entries off the list, unless their mark changed because the record changed again. */
    suspend fun markSent(sent: List<PendingChange>)
}

data class ServerCopy(val record: RawRecord, val expectedUpdatedAt: String?)

data class PendingChange(val key: RecordKey, val mark: String, val record: RawRecord?)

/** The stored updatedAt text a ServerCopy is compared with: null when the record or the field is missing or JSON null. */
fun storedUpdatedAt(record: RawRecord?): String? {
    val element = record?.data?.get("updatedAt") ?: return null
    if (element is JsonNull) return null
    if (element is JsonPrimitive && element.isString) return element.content
    // A value that is not a string never equals a timestamp text, so it gets a prefix no real
    // timestamp can have, followed by its JSON text.
    return "\u0000" + element.toString()
}
