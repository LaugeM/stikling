package app.stikling.storage

import app.stikling.core.storage.PendingChange
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RestoreBatch
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.SyncState
import app.stikling.storage.db.RecordDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private val directoryJson = Json { ignoreUnknownKeys = true }

/** A row as stored. [read] fails with IllegalArgumentException or IllegalStateException when it can't be read. */
internal class StoredRow(val kind: String, val id: String, val body: String) {
    fun read(space: RecordSpace): RawRecord =
        RawRecord.read(space, kind, body).also { check(it.key.id == id) { "A stored record does not match its key." } }
}

internal interface RecordReader {

    fun restoreId(space: RecordSpace): String?

    fun state(space: RecordSpace): SyncState?

    fun readDirectory(personId: String): CollectionDirectory?

    fun many(space: RecordSpace, kind: String, ids: Collection<String>): List<RawRecord>

    /** Up to 250 stored rows of the space after the given one, in key order, read or not. */
    fun firstRows(space: RecordSpace, after: StoredRow?): List<StoredRow>

    fun find(key: RecordKey): RawRecord?

    fun mark(key: RecordKey): String?

    /** Returns the requested space and kind only, including tombstones, in id order. */
    fun list(space: RecordSpace, kind: String): List<RawRecord>

    /** The change-list entries of the space and kinds, in key order, each with the record now. */
    fun pending(space: RecordSpace, kinds: Set<String>, max: Int, after: RecordKey?): List<PendingChange>
}

internal interface RecordWriter : RecordReader {

    /** Replace one raw snapshot without stamping it or filtering its data. */
    fun put(record: RawRecord)

    fun putRestore(batch: RestoreBatch)

    fun putState(space: RecordSpace, state: SyncState)

    fun putDirectory(directory: CollectionDirectory)

    fun queueSpace(space: RecordSpace)

    fun putMark(key: RecordKey, mark: String)

    fun deleteRaw(key: RecordKey)

    fun deleteMark(key: RecordKey)

    fun deleteMarkIfMark(key: RecordKey, mark: String)
}

/**
 * Synchronous record transactions for a caller-owned database and dispatcher. The receiver is
 * valid only inside the call. A write is one all-or-nothing transaction: reads see its earlier
 * writes, and if the action throws, none of its writes may commit. Writes must be serializable
 * with respect to one another, including reads used to decide what to write.
 */
internal class RecordTransactions(
    private val database: RecordDatabase,
    private val dispatcher: CoroutineDispatcher,
) {

    private val access = Mutex()

    suspend fun <T> read(action: RecordReader.() -> T): T = withContext(dispatcher) {
        access.withLock {
            database.transactionWithResult { Reader(database).action() }
        }
    }

    suspend fun <T> write(action: RecordWriter.() -> T): T = withContext(dispatcher) {
        access.withLock {
            database.transactionWithResult { Writer(database).action() }
        }
    }

    private open class Reader(database: RecordDatabase) : RecordReader {

        protected val queries = database.rawRecordsQueries

        // A separate owner key keeps the local restore receipt out of person and collection cursors.
        override fun restoreId(space: RecordSpace) =
            queries.selectState("restore", space.id) { _, id -> id }.executeAsOneOrNull()

        override fun state(space: RecordSpace) =
            queries.selectState(space.owner.storedKey, space.id, ::SyncState).executeAsOneOrNull()

        override fun readDirectory(personId: String): CollectionDirectory? {
            val body = queries.selectDirectory(personId).executeAsOneOrNull() ?: return null
            return try {
                directoryJson.decodeFromString<CollectionDirectory>(body)
            } catch (_: SerializationException) {
                null
            }
        }

        override fun many(space: RecordSpace, kind: String, ids: Collection<String>): List<RawRecord> =
            ids.distinct().chunked(500).flatMap { batch ->
                queries.selectMany(space.owner.storedKey, space.id, kind, batch).executeAsList().map {
                    checked(RecordKey(space, kind, it.record_id), it.body)
                }
            }

        override fun firstRows(space: RecordSpace, after: StoredRow?): List<StoredRow> {
            val owner = space.owner.storedKey
            return if (after == null) {
                queries.firstRecords(owner, space.id, ::StoredRow).executeAsList()
            } else {
                queries.firstRecordsAfter(owner, space.id, after.kind, after.id, ::StoredRow).executeAsList()
            }
        }

        override fun find(key: RecordKey): RawRecord? =
            queries.selectRaw(key.space.owner.storedKey, key.space.id, key.kind, key.id)
                .executeAsOneOrNull()?.let { checked(key, it) }

        override fun mark(key: RecordKey): String? =
            queries.selectMark(key.space.owner.storedKey, key.space.id, key.kind, key.id).executeAsOneOrNull()

        override fun list(space: RecordSpace, kind: String): List<RawRecord> =
            queries.selectKind(space.owner.storedKey, space.id, kind).executeAsList().map {
                checked(RecordKey(space, kind, it.record_id), it.body)
            }

        override fun pending(space: RecordSpace, kinds: Set<String>, max: Int, after: RecordKey?): List<PendingChange> {
            if (max <= 0 || kinds.isEmpty()) return emptyList()
            val owner = space.owner.storedKey
            val rows = if (after == null) {
                queries.pendingChanges(owner, space.id, kinds.toList(), max.toLong()) { kind, recordId, mark, body ->
                    row(space, kind, recordId, mark, body)
                }
            } else {
                queries.pendingChangesAfter(owner, space.id, kinds.toList(), after.kind, after.id, max.toLong()) { kind, recordId, mark, body ->
                    row(space, kind, recordId, mark, body)
                }
            }
            return rows.executeAsList()
        }

        private fun row(space: RecordSpace, kind: String, recordId: String, mark: String, body: String?): PendingChange {
            val key = RecordKey(space, kind, recordId)
            return try {
                PendingChange(key, mark, body?.let { checked(key, it) })
            } catch (_: IllegalArgumentException) {
                PendingChange(key, mark, null, unreadable = true)
            }
        }

        private fun checked(key: RecordKey, json: String): RawRecord =
            RawRecord.read(key.space, key.kind, json).also {
                check(it.key == key) { "A stored record does not match its key." }
            }
    }

    private class Writer(database: RecordDatabase) : Reader(database), RecordWriter {

        override fun putRestore(batch: RestoreBatch) {
            queries.putState("restore", batch.space.id, 0, batch.id)
        }

        override fun putState(space: RecordSpace, state: SyncState) {
            queries.putState(space.owner.storedKey, space.id, state.cursor, state.kinds)
        }

        override fun putDirectory(directory: CollectionDirectory) {
            queries.putDirectory(directory.personId, Json.encodeToString(directory))
        }

        override fun queueSpace(space: RecordSpace) {
            queries.queueAll(space.owner.storedKey, space.id)
        }

        override fun put(record: RawRecord) {
            val (space, kind, id) = record.key
            queries.putRaw(space.owner.storedKey, space.id, kind, id, record.json)
        }

        override fun putMark(key: RecordKey, mark: String) {
            queries.putMark(key.space.owner.storedKey, key.space.id, key.kind, key.id, mark)
        }

        override fun deleteRaw(key: RecordKey) {
            queries.deleteRaw(key.space.owner.storedKey, key.space.id, key.kind, key.id)
        }

        override fun deleteMark(key: RecordKey) {
            queries.deleteMark(key.space.owner.storedKey, key.space.id, key.kind, key.id)
        }

        override fun deleteMarkIfMark(key: RecordKey, mark: String) {
            queries.deleteMarkIfMark(key.space.owner.storedKey, key.space.id, key.kind, key.id, mark)
        }
    }
}

private val RecordOwner.storedKey
    get() = when (this) {
        RecordOwner.Collection -> "collection"
        RecordOwner.Person -> "person"
    }
