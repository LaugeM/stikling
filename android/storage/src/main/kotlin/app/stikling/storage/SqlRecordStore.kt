package app.stikling.storage

import app.stikling.core.backup.BackupLists
import app.stikling.core.backup.space
import app.stikling.core.storage.KindSnapshot
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.PendingChange
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordChanges
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.RestoreBatch
import app.stikling.core.storage.ServerCopy
import app.stikling.core.storage.SelectiveStore
import app.stikling.core.storage.SignInStore
import app.stikling.core.storage.WaitingItem
import app.stikling.core.storage.checkMove
import app.stikling.core.storage.forSignIn
import app.stikling.core.storage.hasMedia
import app.stikling.core.storage.personId
import app.stikling.core.storage.storedUpdatedAt
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.SyncState
import app.stikling.core.sync.guid
import app.stikling.storage.db.RecordDatabase
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone

class RestoreSourceChanged : Exception()

/**
 * A [RecordStore] in a caller-owned SQLite database, through SQLDelight. Every write call is
 * one all-or-nothing transaction on the given dispatcher.
 */
class SqlRecordStore(
    database: RecordDatabase,
    dispatcher: CoroutineDispatcher,
) : SignInStore, SelectiveStore {
    private val pullLock = Mutex()

    override suspend fun <T> withPullLock(block: suspend () -> T): T = pullLock.withLock { block() }

    private val transactions = RecordTransactions(database, dispatcher)

    override suspend fun syncState(space: RecordSpace) = transactions.read { state(space) }

    override suspend fun saveSyncState(space: RecordSpace, state: SyncState) = transactions.write {
        putState(space, state)
    }

    override suspend fun directory(personId: String) = transactions.read { readDirectory(personId) }

    override suspend fun saveDirectory(directory: CollectionDirectory) = transactions.write { putDirectory(directory) }

    override suspend fun queueAll(space: RecordSpace) = transactions.write { queueSpace(space) }

    override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
        transactions.read { many(space, kind, ids) }

    override suspend fun findReadable(space: RecordSpace, kind: String, ids: Collection<String>) =
        transactions.read { readable(space, kind, ids) }

    override suspend fun find(key: RecordKey): RawRecord? = transactions.read { find(key) }

    override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
        rows(space, kind, null).map { it.read(space) }

    override suspend fun forSubject(space: RecordSpace, kind: String, id: String): List<RawRecord> {
        val subject = guid(id) ?: return emptyList()
        return selectSubjects(space, kind, setOf(subject)) { it }
    }

    override suspend fun <T : Any> selectSubjects(
        space: RecordSpace, kind: String, subjects: Set<String>, read: (RawRecord) -> T?,
    ): List<T> = transactions.read { subjectRows(space, kind, subjects) }.mapNotNull { read(it.read(space)) }

    override suspend fun listReadable(space: RecordSpace, kind: String): List<RawRecord> =
        rows(space, kind, null).mapNotNull { it.readOrNull(space) }

    // Reading the rows as JSON can take a while in a large collection, so it is done after the transaction.
    private suspend fun rows(space: RecordSpace, kind: String, mentioning: String?) =
        transactions.read { rows(space, kind, mentioning) }

    override suspend fun <T : Any> select(
        space: RecordSpace, kind: String, mentioning: String?, read: (RawRecord) -> T?,
    ): List<T> = rows(space, kind, mentioning).mapNotNull { read(it.read(space)) }

    override suspend fun <T : Any> changes(
        space: RecordSpace, kind: String, since: Long?, read: (RawRecord) -> T,
    ): RecordChanges<T> {
        val (version, ids, rows) = transactions.read {
            val ids = since?.let { writtenSince(space, kind, it) }
            Triple(version, ids, if (ids == null) rows(space, kind, null) else rowsOf(space, kind, ids))
        }
        return RecordChanges(version, ids, rows.map { read(it.read(space)) })
    }

    override suspend fun countPending(space: RecordSpace, kinds: Set<String>) =
        transactions.read { countChanges(space, kinds) }

    override suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord? = transactions.write {
        find(key)?.let { original ->
            original.editToSave(edits).also { changed ->
                if (changed !== original) {
                    put(changed)
                    putMark(changed.key, newMark())
                }
            }
        }
    }

    override suspend fun readableKeys(space: RecordSpace, kinds: Set<String>): List<RecordKey> = transactions.read {
        val keys = mutableListOf<RecordKey>()
        var after: StoredRow? = null
        while (true) {
            val batch = firstRows(space, after)
            if (batch.isEmpty()) break
            after = batch.last()
            for (row in batch) {
                if (row.kind !in kinds) continue
                try {
                    keys += row.read(space).key
                } catch (_: IllegalArgumentException) {
                } catch (_: IllegalStateException) {
                }
            }
        }
        keys
    }

    override suspend fun moveSignedOut(source: RecordSpace, target: RecordSpace, zone: TimeZone, discard: Boolean) =
        transactions.write {
            checkMove(source, target)
            var left = 0
            var after: StoredRow? = null
            while (true) {
                val batch = firstRows(source, after)
                if (batch.isEmpty()) break
                after = batch.last()
                for (row in batch) {
                    val record = try {
                        row.read(source)
                    } catch (_: IllegalArgumentException) {
                        left++
                        continue
                    } catch (_: IllegalStateException) {
                        left++
                        continue
                    }
                    val key = record.key
                    if (!discard) {
                        record.forSignIn(target, find(key.copy(space = target)), zone)?.let {
                            put(it)
                            putMark(it.key, newMark())
                        }
                    }
                    deleteRaw(key)
                    if (key.hasMedia) putMark(key, newMark()) else deleteMark(key)
                }
            }
            left
        }

    override suspend fun committedRestore(space: RecordSpace) = transactions.read { restoreId(space) }

    /**
     * Start before checking for an empty collection. Sync and edits can run while the picker
     * is open. Compare both spaces before the first write, in the restore transaction itself.
     */
    suspend fun forRestore(collection: RecordSpace, person: RecordSpace): RecordStore {
        val start = transactions.read { version }
        return object : RecordStore by this@SqlRecordStore, SelectiveStore by this@SqlRecordStore {
            override suspend fun saveRestore(
                records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
                batch: RestoreBatch?, checkActive: () -> Unit,
            ) = commitRestore(records, originals, batch, checkActive) {
                if (version != start && BackupLists.all.any { list ->
                    writtenSince(list.space(collection, person), list.kind.name, start)?.isEmpty() != true
                }) throw RestoreSourceChanged()
            }
        }
    }

    override suspend fun saveRestore(
        records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
        batch: RestoreBatch?, checkActive: () -> Unit,
    ) = commitRestore(records, originals, batch, checkActive) {}

    private suspend fun commitRestore(
        records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
        batch: RestoreBatch?, checkActive: () -> Unit, checkSource: RecordReader.() -> Unit,
    ) = transactions.write {
        checkSource()
        // Compare the exact stored text in batches inside the same transaction as the writes.
        for ((group, changes) in records.groupBy { it.key.space to it.key.kind }) {
            val (space, kind) = group
            for (batchRows in changes.chunked(500)) {
                val current = rowsOf(space, kind, batchRows.map { it.key.id }).associateTo(mutableMapOf()) { it.id to it.body }
                for (record in batchRows) {
                    val original = originals.getValue(record.key)
                    check(original == null || original.key == record.key)
                    check(current.put(record.key.id, record.json) == original?.json)
                    put(record)
                    putMark(record.key, newMark())
                }
            }
        }
        if (batch != null) putRestore(batch)
        checkActive()
    }

    override suspend fun saveCheckedEdits(
        source: KindSnapshot, records: List<RawRecord>, checkActive: () -> Unit,
    ): Boolean = transactions.write {
        source.checkEdits(records)
        for ((kind, originals) in source.kinds) {
            val current = rows(source.space, kind, null)
            if (current.size != originals.size || current.any {
                source.byKey[RecordKey(source.space, kind, it.id)]?.json != it.body
            }) return@write false
        }
        records.forEach { put(it); putMark(it.key, newMark()) }
        checkActive() // A lost role or sign-in rolls the transaction back, marks included.
        true
    }

    override suspend fun saveLocal(records: List<RawRecord>) = transactions.write {
        requireOneSpace(records.map { it.key.space })
        records.forEach {
            put(it)
            putMark(it.key, newMark())
        }
    }

    override suspend fun replaceLocal(change: PendingChange, record: RawRecord) = transactions.write {
        requireOneSpace(listOf(change.key.space, record.key.space))
        check(mark(change.key) == change.mark) { "The record changed." }
        deleteRaw(change.key)
        deleteMark(change.key)
        put(record)
        putMark(record.key, newMark())
    }

    override suspend fun saveFromServer(copies: List<ServerCopy>): Set<RecordKey> =
        withPullLock { applyCopies(copies) }

    private suspend fun applyCopies(copies: List<ServerCopy>): Set<RecordKey> = transactions.write {
        requireOneSpace(copies.map { it.record.key.space })
        val written = mutableSetOf<RecordKey>()
        // A first sync comes in pages of new records, so what is here is read and unmarked together.
        for ((kind, group) in copies.groupBy { it.record.key.kind }) {
            val space = group.first().record.key.space
            val here = readable(space, kind, group.map { it.record.key.id }).associateByTo(mutableMapOf()) { it.key }
            val replaced = group.map { it.record }.zip(group.map { it.expectedUpdatedAt }).filter { (record, expected) ->
                (storedUpdatedAt(here[record.key]) == expected).also {
                    if (it) {
                        put(record)
                        here[record.key] = record
                    }
                }
            }.map { it.first.key }
            deleteMarks(space, kind, replaced.map { it.id })
            written += replaced
        }
        written
    }

    override suspend fun pending(
        space: RecordSpace,
        kinds: Set<String>,
        max: Int,
        after: RecordKey?,
    ): List<PendingChange> = transactions.read {
        if (after != null) {
            require(after.space == space) { "The after key must be in the pending space." }
        }
        pending(space, kinds, max, after)
    }

    override suspend fun isPending(key: RecordKey) = transactions.read { mark(key) != null }

    override suspend fun markSent(sent: List<PendingChange>) = transactions.write {
        requireOneSpace(sent.map { it.key.space })
        sent.forEach { deleteMarkIfMark(it.key, it.mark) }
    }

    override suspend fun blockPending(blocked: List<PendingChange>) = transactions.write {
        requireOneSpace(blocked.map { it.key.space })
        blocked.forEach { blockMark(it.key, it.mark) }
    }

    override suspend fun mediaOnlyHere(space: RecordSpace) = transactions.read { mediaOnlyHere(space) }

    override suspend fun noteMediaOnlyHere(keys: List<RecordKey>) = transactions.write { keys.forEach(::noteMedia) }

    override suspend fun forgetMediaOnlyHere(keys: List<RecordKey>) = transactions.write { keys.forEach(::forgetMedia) }

    override suspend fun noteRefused(changes: List<WaitingItem>) = transactions.write { changes.forEach(::noteRefused) }

    override suspend fun turnedAwayMark(key: RecordKey) = transactions.read { turnedAwayMark(key) }

    override suspend fun noteRefusedUploads(uploads: List<WaitingItem>) =
        transactions.write { uploads.forEach(::noteRefusedUpload) }

    override suspend fun recordSpaces() = transactions.read { recordSpaces() }

    override suspend fun people() = transactions.read { people() }

    override suspend fun onlyHere(space: RecordSpace) = transactions.read { onlyHere(space) }

    override suspend fun removePerson(
        personId: String, media: Set<RecordSpace>, accepted: Set<WaitingItem>, uploads: Set<WaitingItem>,
    ) = transactions.write {
        val own = RecordSpace(RecordOwner.Person, personId)
        require(own.personId == personId) { "Records saved with no account don't belong to a person." }
        require((media + uploads.map { it.key.space }).all { it.personId == personId }) {
            "These images belong to someone else."
        }
        val collections = spaceIds().map { RecordSpace(RecordOwner.Collection, it) }.filter { it.personId == personId }
        val spaces = media + collections + own
        if (spaces.any { !accepted.containsAll(onlyHere(it).records) }) return@write false
        for (space in spaces) {
            // An earlier removal can still be waiting for its last upload entry to be cleared.
            val unfinished = removedUploads(space)
            deleteSpace(space.id)
            putRemoval(space)
            unfinished.forEach(::putRemovedUpload)
        }
        uploads.forEach(::putRemovedUpload)
        deleteDirectory(personId)
        true
    }

    override suspend fun removals() = transactions.read { removals() }

    override suspend fun removedUploads(space: RecordSpace) = transactions.read { removedUploads(space) }

    override suspend fun removalDone(space: RecordSpace) = transactions.write { deleteRemoval(space) }

    /** Runs [block] while every write waits, so the database file can be copied. */
    suspend fun <T> holdingWrites(block: () -> T): T = transactions.write { block() }

    private fun requireOneSpace(spaces: List<RecordSpace>) {
        val first = spaces.firstOrNull() ?: return
        require(spaces.all { it == first }) { "One call works in a single record space." }
    }

    private fun newMark(): String = Uuid.random().toString()
}
