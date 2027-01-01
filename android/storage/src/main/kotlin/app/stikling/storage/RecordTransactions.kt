package app.stikling.storage

import app.stikling.core.storage.OnlyHere
import app.stikling.core.storage.PendingChange
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RestoreBatch
import app.stikling.core.storage.WaitingItem
import app.stikling.core.storage.subjectId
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

    fun readOrNull(space: RecordSpace): RawRecord? = try {
        read(space)
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    }
}

internal interface RecordReader {

    fun restoreId(space: RecordSpace): String?

    fun state(space: RecordSpace): SyncState?

    fun readDirectory(personId: String): CollectionDirectory?

    fun many(space: RecordSpace, kind: String, ids: Collection<String>): List<RawRecord>

    /** As [many] without the rows that can't be read, for the server's copies to take their place. */
    fun readable(space: RecordSpace, kind: String, ids: Collection<String>): List<RawRecord>

    /** Up to 250 stored rows of the space after the given one, in key order, read or not. */
    fun firstRows(space: RecordSpace, after: StoredRow?): List<StoredRow>

    fun find(key: RecordKey): RawRecord?

    fun mark(key: RecordKey): String?

    fun turnedAwayMark(key: RecordKey): String?

    /** The space and kind only, including tombstones, in id order. With [mentioning], only rows with that id in them. */
    fun rows(space: RecordSpace, kind: String, mentioning: String?): List<StoredRow>

    fun subjectRows(space: RecordSpace, kind: String, subjects: Set<String>): List<StoredRow>

    fun rowsOf(space: RecordSpace, kind: String, ids: Collection<String>): List<StoredRow>

    /** Goes up with every write of a record. */
    val version: Long

    /** The ids of the records written or removed after [since], or null when that is no longer known. */
    fun writtenSince(space: RecordSpace, kind: String, since: Long): Set<String>?

    fun countChanges(space: RecordSpace, kinds: Set<String>): Int

    /** The change-list entries of the space and kinds, in key order, each with the record now. */
    fun pending(space: RecordSpace, kinds: Set<String>, max: Int, after: RecordKey?): List<PendingChange>

    fun recordSpaces(): Set<RecordSpace>

    fun people(): Set<String>

    fun mediaOnlyHere(space: RecordSpace): List<RecordKey>

    fun onlyHere(space: RecordSpace): OnlyHere

    /** Every space id in any table, also those of other owner keys. */
    fun spaceIds(): Set<String>

    fun removals(): Set<RecordSpace>

    fun removedUploads(space: RecordSpace): Set<WaitingItem>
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

    fun deleteMarks(space: RecordSpace, kind: String, ids: List<String>)

    fun deleteMarkIfMark(key: RecordKey, mark: String)

    /** Keep the same mark on the list blocked by the role. */
    fun blockMark(key: RecordKey, mark: String)

    fun noteMedia(key: RecordKey)

    fun forgetMedia(key: RecordKey)

    fun noteRefused(change: WaitingItem)

    fun noteRefusedUpload(upload: WaitingItem)

    fun deleteSpace(id: String)

    fun deleteDirectory(personId: String)

    fun putRemoval(space: RecordSpace)

    fun putRemovedUpload(upload: WaitingItem)

    fun deleteRemoval(space: RecordSpace)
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
    private val written = WrittenRecords()

    suspend fun <T> read(action: RecordReader.() -> T): T = withContext(dispatcher) {
        access.withLock {
            database.transactionWithResult { Reader(database, written).action() }
        }
    }

    suspend fun <T> write(action: RecordWriter.() -> T): T = withContext(dispatcher) {
        access.withLock {
            database.transactionWithResult { Writer(database, written).action() }
        }
    }

    private open class Reader(database: RecordDatabase, protected val written: WrittenRecords) : RecordReader {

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
            rows(space, kind, ids).map { it.read(space) }

        override fun readable(space: RecordSpace, kind: String, ids: Collection<String>): List<RawRecord> =
            rows(space, kind, ids).mapNotNull { it.readOrNull(space) }

        private fun rows(space: RecordSpace, kind: String, ids: Collection<String>): List<StoredRow> =
            ids.distinct().chunked(500).flatMap { batch ->
                queries.selectMany(space.owner.storedKey, space.id, kind, batch) { id, body -> StoredRow(kind, id, body) }
                    .executeAsList()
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
            storedMark(key.space.owner.storedKey, key) ?: storedMark(key.space.droppedKey, key)

        protected fun storedMark(list: String, key: RecordKey) =
            queries.selectMark(list, key.space.id, key.kind, key.id).executeAsOneOrNull()

        override fun turnedAwayMark(key: RecordKey): String? =
            storedMark(key.space.droppedKey, key)
                ?: storedMark(key.space.owner.storedKey, key)?.takeIf { it == storedMark(key.space.refusedKey, key) }

        override fun rows(space: RecordSpace, kind: String, mentioning: String?): List<StoredRow> {
            val owner = space.owner.storedKey
            val query = if (mentioning == null) {
                queries.selectKind(owner, space.id, kind) { id, body -> StoredRow(kind, id, body) }
            } else {
                queries.selectMentioning(owner, space.id, kind, mentioning) { id, body -> StoredRow(kind, id, body) }
            }
            return query.executeAsList()
        }

        override fun subjectRows(space: RecordSpace, kind: String, subjects: Set<String>): List<StoredRow> {
            val batches = subjects.chunked(500)
            val rows = batches.flatMap { batch ->
                queries.selectSubjects(space.owner.storedKey, space.id, kind, batch) { id, body -> StoredRow(kind, id, body) }
                    .executeAsList()
            }
            return if (batches.size <= 1) rows else rows.sortedBy { it.id }
        }

        override fun rowsOf(space: RecordSpace, kind: String, ids: Collection<String>): List<StoredRow> =
            ids.chunked(500).flatMap { batch ->
                queries.selectMany(space.owner.storedKey, space.id, kind, batch) { id, body -> StoredRow(kind, id, body) }
                    .executeAsList()
            }

        override val version get() = written.version

        override fun writtenSince(space: RecordSpace, kind: String, since: Long) = written.since(space, kind, since)

        override fun countChanges(space: RecordSpace, kinds: Set<String>): Int =
            queries.countChanges(space.owner.storedKey, space.id, kinds).executeAsOne().toInt()

        override fun pending(space: RecordSpace, kinds: Set<String>, max: Int, after: RecordKey?): List<PendingChange> {
            if (max <= 0 || kinds.isEmpty()) return emptyList()
            fun entry(kind: String, id: String, mark: String, body: String?) = row(space, kind, id, mark, body)
            fun page(owner: String): List<PendingChange> {
                val query = if (after == null) {
                    queries.pendingChanges(owner, space.id, kinds.toList(), max.toLong(), ::entry)
                } else {
                    queries.pendingChangesAfter(owner, space.id, kinds.toList(), after.kind, after.id, max.toLong(), ::entry)
                }
                return query.executeAsList()
            }

            val active = page(space.owner.storedKey)
            // Older versions moved the mark to this list and never read it again. The record itself
            // still belongs to the collection, so the join for these marks has no body.
            val blocked = page(space.droppedKey)
            if (blocked.isEmpty()) return active
            val batch = (active + blocked.map { it.copy(blocked = true) })
                .sortedWith(compareBy({ it.key.kind }, { it.key.id })).take(max)
            val bodies = batch.filter { it.blocked }.groupBy { it.key.kind }.mapValues { (kind, changes) ->
                rowsOf(space, kind, changes.map { it.key.id }).associate { it.id to it.body }
            }
            return batch.map { change ->
                if (!change.blocked) return@map change
                val key = change.key
                entry(key.kind, key.id, change.mark, bodies.getValue(key.kind)[key.id]).copy(blocked = true)
            }
        }

        override fun recordSpaces(): Set<RecordSpace> =
            queries.recordSpaces().executeAsList()
                .mapNotNull { row -> storedOwner(row.owner_key)?.let { RecordSpace(it, row.space_id) } }.toSet()

        override fun people(): Set<String> = queries.directoryPeople().executeAsList().toSet()

        override fun mediaOnlyHere(space: RecordSpace) = listed(MEDIA_NOTES, space).map { it.key }

        override fun onlyHere(space: RecordSpace): OnlyHere {
            val owner = space.owner.storedKey
            val (readable, unreadable) = queries.changedRecords(owner, space.id, owner) { kind, id, mark, body ->
                WaitingItem(RecordKey(space, kind, id), mark) to try {
                    StoredRow(kind, id, body).read(space)
                    true
                } catch (_: IllegalArgumentException) {
                    false
                } catch (_: IllegalStateException) {
                    false
                }
            }.executeAsList().partition { it.second }
            val refused = listed(space.refusedKey, space).toSet()
            val (turnedAway, changes) = readable.map { it.first }.partition { it in refused }
            val blocked = queries.changedRecords(space.droppedKey, space.id, owner) { kind, id, mark, _ ->
                WaitingItem(RecordKey(space, kind, id), mark)
            }.executeAsList()
            val collection = space.owner == RecordOwner.Collection
            val notes = if (collection) listed(MEDIA_NOTES, space) else emptyList()
            val refusedUploads = if (collection) listed(REFUSED_UPLOADS, space).toSet() else emptySet()
            return OnlyHere(
                changes = changes,
                unreadable = unreadable.map { it.first },
                turnedAway = turnedAway + blocked,
                blocked = blocked.toSet(),
                disowned = blocked.filter { it in refused }.toSet() + notes.filter { it in refusedUploads },
                media = notes,
                refusedUploads = refusedUploads,
            )
        }

        private fun listed(list: String, space: RecordSpace): List<WaitingItem> =
            queries.listedItems(list, space.id) { kind, id, mark -> WaitingItem(RecordKey(space, kind, id), mark) }
                .executeAsList()

        override fun removedUploads(space: RecordSpace): Set<WaitingItem> = listed(REMOVED_UPLOADS, space).toSet()

        override fun spaceIds(): Set<String> = queries.allSpaceIds().executeAsList().toSet()

        override fun removals(): Set<RecordSpace> =
            queries.statesOf(REMOVED).executeAsList()
                .mapNotNull { row -> storedOwner(row.kinds)?.let { RecordSpace(it, row.space_id) } }.toSet()

        private fun row(space: RecordSpace, kind: String, recordId: String, mark: String, body: String?): PendingChange {
            val key = RecordKey(space, kind, recordId)
            return try {
                PendingChange(key, mark, body?.let { checked(key, it) })
            } catch (_: IllegalArgumentException) {
                PendingChange(key, mark, null, unreadable = true)
            } catch (_: IllegalStateException) {
                PendingChange(key, mark, null, unreadable = true)
            }
        }

        private fun checked(key: RecordKey, json: String): RawRecord =
            RawRecord.read(key.space, key.kind, json).also {
                check(it.key == key) { "A stored record does not match its key." }
            }
    }

    private class Writer(database: RecordDatabase, written: WrittenRecords) : Reader(database, written), RecordWriter {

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
            queries.deleteListed(space.droppedKey, space.id)
            // Only a collection puts its bytes back on the upload list.
            if (space.owner == RecordOwner.Collection) queries.deleteListed(MEDIA_NOTES, space.id)
        }

        override fun put(record: RawRecord) {
            val (space, kind, id) = record.key
            queries.putRaw(space.owner.storedKey, space.id, kind, id, record.json, record.data.subjectId())
            written.add(record.key)
        }

        override fun putMark(key: RecordKey, mark: String) {
            queries.putMark(key.space.owner.storedKey, key.space.id, key.kind, key.id, mark)
            queries.deleteMark(key.space.droppedKey, key.space.id, key.kind, key.id)
        }

        override fun deleteRaw(key: RecordKey) {
            queries.deleteRaw(key.space.owner.storedKey, key.space.id, key.kind, key.id)
            written.add(key)
            forgetMedia(key)
        }

        override fun deleteMark(key: RecordKey) {
            queries.deleteMark(key.space.owner.storedKey, key.space.id, key.kind, key.id)
            queries.deleteMark(key.space.droppedKey, key.space.id, key.kind, key.id)
        }

        override fun deleteMarks(space: RecordSpace, kind: String, ids: List<String>) {
            for (batch in ids.chunked(500)) {
                queries.deleteMarks(space.owner.storedKey, space.id, kind, batch)
                queries.deleteMarks(space.droppedKey, space.id, kind, batch)
            }
        }

        override fun deleteMarkIfMark(key: RecordKey, mark: String) {
            queries.deleteMarkIfMark(key.space.owner.storedKey, key.space.id, key.kind, key.id, mark)
            queries.deleteMarkIfMark(key.space.droppedKey, key.space.id, key.kind, key.id, mark)
        }

        override fun blockMark(key: RecordKey, mark: String) {
            if (storedMark(key.space.owner.storedKey, key) != mark) return
            queries.deleteMark(key.space.owner.storedKey, key.space.id, key.kind, key.id)
            queries.putMark(key.space.droppedKey, key.space.id, key.kind, key.id, mark)
        }

        override fun noteMedia(key: RecordKey) {
            queries.putMark(MEDIA_NOTES, key.space.id, key.kind, key.id, "")
        }

        override fun noteRefused(change: WaitingItem) {
            // A refusal of the data itself is no longer a role block.
            val (key, mark) = change
            if (storedMark(key.space.droppedKey, key) == mark) putMark(key, mark)
            queries.putMark(key.space.refusedKey, key.space.id, key.kind, key.id, mark)
        }

        override fun noteRefusedUpload(upload: WaitingItem) {
            queries.putMark(REFUSED_UPLOADS, upload.key.space.id, upload.key.kind, upload.key.id, upload.mark)
        }

        override fun forgetMedia(key: RecordKey) {
            queries.deleteMark(MEDIA_NOTES, key.space.id, key.kind, key.id)
        }

        override fun deleteSpace(id: String) {
            queries.deleteSpaceRecords(id)
            written.forget()
            queries.deleteSpaceChanges(id)
            queries.deleteSpaceStates(id)
        }

        override fun deleteDirectory(personId: String) {
            queries.deleteDirectory(personId)
        }

        override fun putRemoval(space: RecordSpace) {
            queries.putState(REMOVED, space.id, 0, space.owner.storedKey)
        }

        override fun putRemovedUpload(upload: WaitingItem) {
            val (space, kind, id) = upload.key
            queries.putMark(REMOVED_UPLOADS, space.id, kind, id, upload.mark)
        }

        override fun deleteRemoval(space: RecordSpace) {
            queries.deleteListed(REMOVED_UPLOADS, space.id)
            queries.deleteState(REMOVED, space.id)
        }
    }
}

/**
 * Which records this store object has written, so a reader can ask for what is new. Only used inside a transaction.
 * One that is rolled back leaves its records here, and then they are only read once more than needed.
 */
internal class WrittenRecords {
    private class Kind(var from: Long) {
        val ids = HashMap<String, Long>()
    }

    private val kinds = HashMap<Pair<RecordSpace, String>, Kind>()

    /** What was written up to here is no longer known, for the kinds without a number of their own. */
    private var from = 0L

    var version = 0L
        private set

    fun add(key: RecordKey) {
        version++
        val kind = kinds.getOrPut(key.space to key.kind) { Kind(from) }
        // A first sync writes every record. Past this many it is as well to read the kind again.
        if (kind.ids.size >= MAX_WRITTEN && key.id !in kind.ids) {
            kind.ids.clear()
            kind.from = version
        } else {
            kind.ids[key.id] = version
        }
    }

    fun forget() {
        version++
        kinds.clear()
        from = version
    }

    fun since(space: RecordSpace, kind: String, since: Long): Set<String>? {
        val written = kinds[space to kind] ?: return if (since < from) null else emptySet()
        if (since < written.from) return null
        return written.ids.filterValues { it > since }.keys
    }
}

private const val MAX_WRITTEN = 1_000

// These lists use their own owner keys in the same tables as ordinary changes and cursors.
private const val REMOVED = "removed"
private const val REMOVED_UPLOADS = "removed-uploads"
private const val REFUSED_UPLOADS = "refused-uploads"
private const val MEDIA_NOTES = "dropped-media"
private val RecordSpace.droppedKey get() = "dropped-" + owner.storedKey
private val RecordSpace.refusedKey get() = "refused-" + owner.storedKey

private fun storedOwner(key: String) = RecordOwner.entries.firstOrNull { it.storedKey == key }

private val RecordOwner.storedKey
    get() = when (this) {
        RecordOwner.Collection -> "collection"
        RecordOwner.Person -> "person"
    }
