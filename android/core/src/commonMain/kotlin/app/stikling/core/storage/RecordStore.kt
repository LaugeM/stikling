package app.stikling.core.storage

import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.SyncState
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * Platform storage of raw records with their change list. Each write call is one
 * all-or-nothing transaction, and apart from saveRestore every record it is given must be in one space
 * (on the web each collection is its own IndexedDB database). A restore and a checked bulk edit verify
 * their inputs again inside the transaction. Other writes that depend on what was read must perform
 * their own checks.
 */
interface RecordStore {
    /** The last batch committed for this collection. Only disk-backed media needs recovery. */
    suspend fun committedRestore(space: RecordSpace): String? = null

    /** Commit both spaces and their change marks together. Abort if any input changed during restore. */
    suspend fun saveRestore(
        records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
        batch: RestoreBatch? = null, checkActive: () -> Unit,
    ) {
        error("Restore not supported")
    }

    suspend fun find(key: RecordKey): RawRecord?

    suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>): List<RawRecord>

    /**
     * As [findMany], but a stored record that can't be read is left out. Only for a pull, where the
     * server's copy takes its place. Anywhere else a missing record can mean that its images are
     * freed, so the other reads fail on one.
     */
    suspend fun findReadable(space: RecordSpace, kind: String, ids: Collection<String>): List<RawRecord> =
        findMany(space, kind, ids)

    /** The given space and kind only, tombstones included, in id order. */
    suspend fun list(space: RecordSpace, kind: String): List<RawRecord>

    /** As [list] without the rows that can't be read. Only where leaving one out keeps what belongs to it. */
    suspend fun listReadable(space: RecordSpace, kind: String): List<RawRecord> = list(space, kind)

    /** Read, apply the edits with [RawRecord.editToSave], write, and put the record on the change list. Null when missing. */
    suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord?

    /** Apply local edits to a freshly fetched base in one write, without saving it over pending edits first. */
    suspend fun edit(base: RawRecord, edits: List<JsonEdit>): RawRecord =
        base.editToSave(edits).also { saveLocal(listOf(it)) }

    /**
     * Commit edits only if the complete listed kinds still have exactly their original records, including tombstones.
     * Checks newly inserted rows as well as edited/deleted ones, and [checkActive], in the write transaction.
     * False means nothing was saved. Stores without the guard must not fall back to an unconditional write.
     */
    suspend fun saveCheckedEdits(
        source: KindSnapshot, records: List<RawRecord>, checkActive: () -> Unit,
    ): Boolean = error("Checked collection edits are not supported")

    /** New records and restores (BackupMerge's toSave): write each and put it on the change list. */
    suspend fun saveLocal(records: List<RawRecord>)

    /**
     * Put [record] on the change list in place of the one [change] was read from, which may have
     * another id. Both happen in one transaction. Fails when that one has changed since it was read.
     */
    suspend fun replaceLocal(change: PendingChange, record: RawRecord) {
        error("Not supported")
    }

    /**
     * Exclude [saveFromServer] while checking and writing a local answer. This lock is outside
     * the database transaction. Do not fetch over the network or take it again inside [block].
     */
    suspend fun <T> withPullLock(block: suspend () -> T): T

    /** Pulled copies, each written only if the stored updatedAt text still equals
     *  expectedUpdatedAt (null: still missing, or stored but unreadable). A written copy comes off the
     *  change list, also when the change waiting there was the unreadable one. */
    suspend fun saveFromServer(copies: List<ServerCopy>): Set<RecordKey>

    /** Up to max change-list entries after `after`, in key order, each with the record as it is now. */
    suspend fun pending(space: RecordSpace, kinds: Set<String>, max: Int, after: RecordKey?): List<PendingChange>

    /** Whether the record is on the change list: the server hasn't taken it as it is now, or refused it. */
    suspend fun isPending(key: RecordKey): Boolean

    /** Take sent entries off the list, unless their mark changed because the record changed again. */
    suspend fun markSent(sent: List<PendingChange>)

    /**
     * Keep these changes in [pending] for the next role check. Exclude them from the count of work
     * a background job can send. As with [markSent], a newer mark is a different change.
     */
    suspend fun blockPending(blocked: List<PendingChange>) {}

    /** Uploads left off the list because the role could not send them, or the record looked deleted. */
    suspend fun mediaOnlyHere(space: RecordSpace): List<RecordKey> = emptyList()

    /** Remembers photos and files left off the upload lists whose bytes may be only here. */
    suspend fun noteMediaOnlyHere(keys: List<RecordKey>) {}

    /** The server has these now, or they are gone from here. [queueAll] forgets all of a space's notes. */
    suspend fun forgetMediaOnlyHere(keys: List<RecordKey>) {}

    /**
     * Remembers changes the server refused. They stay on the change list and are tried again, but
     * signing in is no way to get them sent. A change with a new mark is a new one.
     */
    suspend fun noteRefused(changes: List<WaitingItem>) {}

    /** The mark of the record's last change when the server refused it or the role can't send it, until it is changed again. */
    suspend fun turnedAwayMark(key: RecordKey): String? = null

    /** The same for photos and files that stay on the upload list, also by the mark [waitingFor] gives. */
    suspend fun noteRefusedUploads(uploads: List<WaitingItem>) {}

    /** Give every record in this space a fresh change mark, including tombstones. */
    suspend fun queueAll(space: RecordSpace)

    suspend fun syncState(space: RecordSpace): SyncState?
    suspend fun saveSyncState(space: RecordSpace, state: SyncState)

    suspend fun directory(personId: String): CollectionDirectory?
    suspend fun saveDirectory(directory: CollectionDirectory)
}

/** Links a staged media directory to the transaction that installs its records. */
data class RestoreBatch(val space: RecordSpace, val id: String)

data class ServerCopy(val record: RawRecord, val expectedUpdatedAt: String?)

data class PendingChange(
    val key: RecordKey,
    val mark: String,
    val record: RawRecord?,
    /** A missing record can be cleared. An unreadable one must stay pending. */
    val unreadable: Boolean = false,
    /** The last sync could not send this change with the role it had. */
    val blocked: Boolean = false,
)

/** The stored updatedAt text a ServerCopy is compared with: null when the record or the field is missing or JSON null. */
fun storedUpdatedAt(record: RawRecord?): String? {
    val element = record?.data?.get("updatedAt") ?: return null
    if (element is JsonNull) return null
    if (element is JsonPrimitive && element.isString) return element.content
    // A value that is not a string never equals a timestamp text, so it gets a prefix no real
    // timestamp can have, followed by its JSON text.
    return "\u0000" + element.toString()
}
