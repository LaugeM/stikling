package app.stikling.storage.contract

import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.PendingChange
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.RestoreBatch
import app.stikling.core.storage.ServerCopy
import app.stikling.core.storage.SignInStore
import app.stikling.core.storage.checkMove
import app.stikling.core.storage.forSignIn
import app.stikling.core.storage.hasMedia
import app.stikling.core.storage.storedUpdatedAt
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.SyncState
import kotlin.uuid.Uuid
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone

/**
 * A [RecordStore] held in memory, for tests and for the web spike; it never persists anything.
 * Each write works on copies of the maps and replaces them only when the whole call succeeded,
 * so a failure keeps nothing.
 */
class MemoryRecordStore : SignInStore {
    private val pullLock = Mutex()

    override suspend fun <T> withPullLock(block: suspend () -> T): T = pullLock.withLock { block() }

    private val mutex = Mutex()
    private var records = emptyMap<RecordKey, RawRecord>()
    private var marks = emptyMap<RecordKey, String>()

    private val states = mutableMapOf<RecordSpace, SyncState>()
    private val directories = mutableMapOf<String, CollectionDirectory>()

    override suspend fun syncState(space: RecordSpace) = mutex.withLock { states[space] }

    override suspend fun saveSyncState(space: RecordSpace, state: SyncState) = mutex.withLock {
        states[space] = state
    }

    override suspend fun directory(personId: String) = mutex.withLock {
        directories[personId]?.let { it.copy(collections = it.collections.toList()) }
    }

    override suspend fun saveDirectory(directory: CollectionDirectory) = mutex.withLock {
        directories[directory.personId] = directory.copy(collections = directory.collections.toList())
    }

    override suspend fun queueAll(space: RecordSpace) = mutex.withLock {
        marks = marks + records.keys.filter { it.space == space }.associateWith { newMark() }
    }

    override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) = mutex.withLock {
        ids.distinct().mapNotNull { records[RecordKey(space, kind, it)] }
    }

    override suspend fun find(key: RecordKey): RawRecord? = mutex.withLock { records[key] }

    override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> = mutex.withLock {
        records.values
            .filter { it.key.space == space && it.key.kind == kind }
            .sortedBy { it.key.id }
    }

    override suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord? = mutex.withLock {
        val original = records[key] ?: return@withLock null
        val changed = original.edit(edits)
        if (changed !== original) {
            records = records + (changed.key to changed)
            marks = marks + (changed.key to newMark())
        }
        changed
    }

    override suspend fun readableKeys(space: RecordSpace, kinds: Set<String>): List<RecordKey> = mutex.withLock {
        records.keys.filter { it.space == space && it.kind in kinds }.sortedWith(compareBy({ it.kind }, { it.id }))
    }

    override suspend fun moveSignedOut(source: RecordSpace, target: RecordSpace, zone: TimeZone, discard: Boolean) = mutex.withLock {
        checkMove(source, target)
        val next = records.toMutableMap()
        val changes = marks.toMutableMap()
        for ((key, record) in records) {
            if (key.space != source) continue
            if (!discard) {
                record.forSignIn(target, records[key.copy(space = target)], zone)?.let {
                    next[it.key] = it
                    changes[it.key] = newMark()
                }
            }
            next.remove(key)
            if (key.hasMedia) changes[key] = newMark() else changes.remove(key)
        }
        records = next
        marks = changes
        0
    }

    private val restoreIds = mutableMapOf<RecordSpace, String>()

    override suspend fun committedRestore(space: RecordSpace) = mutex.withLock { restoreIds[space] }

    override suspend fun saveRestore(
        records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
        batch: RestoreBatch?, checkActive: () -> Unit,
    ) = mutex.withLock {
        val next = this.records.toMutableMap()
        val pending = marks.toMutableMap()
        for (record in records) {
            check(next[record.key] == originals.getValue(record.key))
            next[record.key] = record
            pending[record.key] = newMark()
        }
        checkActive()
        if (batch != null) restoreIds[batch.space] = batch.id
        this.records = next
        marks = pending
    }

    override suspend fun saveLocal(records: List<RawRecord>) = mutex.withLock {
        requireOneSpace(records.map { it.key.space })
        var newRecords = this.records
        var newMarks = marks
        for (record in records) {
            newRecords = newRecords + (record.key to record)
            newMarks = newMarks + (record.key to newMark())
        }
        this.records = newRecords
        marks = newMarks
    }

    override suspend fun replaceLocal(change: PendingChange, record: RawRecord) = mutex.withLock {
        requireOneSpace(listOf(change.key.space, record.key.space))
        check(marks[change.key] == change.mark) { "The record changed." }
        records = records - change.key + (record.key to record)
        marks = marks - change.key + (record.key to newMark())
    }

    override suspend fun saveFromServer(copies: List<ServerCopy>): Set<RecordKey> =
        withPullLock { applyCopies(copies) }

    private suspend fun applyCopies(copies: List<ServerCopy>): Set<RecordKey> = mutex.withLock {
        requireOneSpace(copies.map { it.record.key.space })
        var newRecords = records
        var newMarks = marks
        val written = mutableSetOf<RecordKey>()
        for (copy in copies) {
            if (storedUpdatedAt(newRecords[copy.record.key]) == copy.expectedUpdatedAt) {
                newRecords = newRecords + (copy.record.key to copy.record)
                newMarks = newMarks - copy.record.key
                written += copy.record.key
            }
        }
        records = newRecords
        marks = newMarks
        written
    }

    override suspend fun pending(
        space: RecordSpace,
        kinds: Set<String>,
        max: Int,
        after: RecordKey?,
    ): List<PendingChange> = mutex.withLock {
        if (after != null) {
            require(after.space == space) { "The after key must be in the pending space." }
        }
        if (max <= 0 || kinds.isEmpty()) return@withLock emptyList()
        marks.entries
            .asSequence()
            .filter { it.key.space == space }
            .filter { after == null || it.key.isAfter(after) }
            .filter { it.key.kind in kinds }
            .sortedWith(compareBy({ it.key.kind }, { it.key.id }))
            .take(max)
            .map { (key, mark) -> PendingChange(key, mark, records[key]) }
            .toList()
    }

    override suspend fun markSent(sent: List<PendingChange>) = mutex.withLock {
        requireOneSpace(sent.map { it.key.space })
        var newMarks = marks
        for (entry in sent) {
            if (newMarks[entry.key] == entry.mark) newMarks = newMarks - entry.key
        }
        marks = newMarks
    }

    /** Strictly after `after` in the kind then id order that pending uses. */
    private fun RecordKey.isAfter(after: RecordKey): Boolean =
        kind.compareTo(after.kind) > 0 || (kind == after.kind && id.compareTo(after.id) > 0)

    private fun requireOneSpace(spaces: List<RecordSpace>) {
        val first = spaces.firstOrNull() ?: return
        require(spaces.all { it == first }) { "One call works in a single record space." }
    }

    private fun newMark(): String = Uuid.random().toString()
}
