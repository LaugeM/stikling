package app.stikling.storage.contract

import app.stikling.core.storage.KindSnapshot
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.OnlyHere
import app.stikling.core.storage.PendingChange
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.RestoreBatch
import app.stikling.core.storage.ServerCopy
import app.stikling.core.storage.SignInStore
import app.stikling.core.storage.WaitingItem
import app.stikling.core.storage.checkMove
import app.stikling.core.storage.forSignIn
import app.stikling.core.storage.hasMedia
import app.stikling.core.storage.personId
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
        set(value) {
            // A record changed again is on the list, so the note about its last change goes.
            dropped = dropped - (value.keys - field.keys)
            field = value
        }
    private var dropped = emptyMap<RecordKey, String>()
    private var mediaNotes = emptySet<RecordKey>()
    private var removed = emptySet<RecordSpace>()
    private var lost = emptySet<WaitingItem>()
    private var refused = emptySet<WaitingItem>()
    private var refusedUploads = emptySet<WaitingItem>()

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
        mediaNotes = mediaNotes.filter { it.space != space }.toSet()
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
        val changed = original.editToSave(edits)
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
        dropped = dropped.filterKeys { it.space != source }
        mediaNotes = mediaNotes.filter { it.space != source }.toSet()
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

    override suspend fun saveCheckedEdits(
        source: KindSnapshot, records: List<RawRecord>, checkActive: () -> Unit,
    ): Boolean = mutex.withLock {
        source.checkEdits(records)
        if (this.records.filterKeys { it.space == source.space && it.kind in source.kinds } != source.byKey)
            return@withLock false
        val next = this.records + records.associateBy { it.key }
        val pending = marks + records.associate { it.key to newMark() }
        checkActive()
        this.records = next
        marks = pending
        true
    }

    override suspend fun saveLocal(records: List<RawRecord>) = mutex.withLock {
        requireOneSpace(records.map { it.key.space })
        if (records.isEmpty()) return@withLock
        val newRecords = this.records.toMutableMap()
        val newMarks = marks.toMutableMap()
        for (record in records) {
            newRecords[record.key] = record
            newMarks[record.key] = newMark()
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
        if (copies.isEmpty()) return@withLock emptySet()
        val newRecords = records.toMutableMap()
        val newMarks = marks.toMutableMap()
        val newDropped = dropped.toMutableMap()
        val written = mutableSetOf<RecordKey>()
        for (copy in copies) {
            if (storedUpdatedAt(newRecords[copy.record.key]) == copy.expectedUpdatedAt) {
                newRecords[copy.record.key] = copy.record
                newMarks.remove(copy.record.key)
                newDropped.remove(copy.record.key)
                written += copy.record.key
            }
        }
        records = newRecords
        marks = newMarks
        dropped = newDropped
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
        (dropped + marks).entries
            .asSequence()
            .filter { it.key.space == space }
            .filter { after == null || it.key.isAfter(after) }
            .filter { it.key.kind in kinds }
            .sortedWith(compareBy({ it.key.kind }, { it.key.id }))
            .take(max)
            .map { (key, mark) -> PendingChange(key, mark, records[key], blocked = key in dropped) }
            .toList()
    }

    override suspend fun isPending(key: RecordKey) = mutex.withLock { key in marks || key in dropped }

    override suspend fun markSent(sent: List<PendingChange>) = mutex.withLock {
        requireOneSpace(sent.map { it.key.space })
        if (sent.isEmpty()) return@withLock
        val newMarks = marks.toMutableMap()
        for (entry in sent) {
            if (newMarks[entry.key] == entry.mark) newMarks.remove(entry.key)
        }
        marks = newMarks
        dropped = dropped - sent.filter { dropped[it.key] == it.mark }.map { it.key }.toSet()
    }

    override suspend fun blockPending(blocked: List<PendingChange>) = mutex.withLock {
        requireOneSpace(blocked.map { it.key.space })
        val paused = blocked.filter { marks[it.key] == it.mark }.associate { it.key to it.mark }
        marks = marks - paused.keys
        dropped = dropped + paused
    }

    override suspend fun mediaOnlyHere(space: RecordSpace) = mutex.withLock {
        mediaNotes.filter { it.space == space }.sortedWith(compareBy({ it.kind }, { it.id }))
    }

    override suspend fun noteMediaOnlyHere(keys: List<RecordKey>) = mutex.withLock { mediaNotes = mediaNotes + keys }

    override suspend fun forgetMediaOnlyHere(keys: List<RecordKey>) =
        mutex.withLock { mediaNotes = mediaNotes - keys.toSet() }

    override suspend fun noteRefused(changes: List<WaitingItem>) = mutex.withLock {
        marks = marks + changes.filter { dropped[it.key] == it.mark }.associate { it.key to it.mark }
        refused = refused + changes
    }

    override suspend fun turnedAwayMark(key: RecordKey) = mutex.withLock {
        marks[key]?.takeIf { WaitingItem(key, it) in refused } ?: dropped[key]
    }

    override suspend fun noteRefusedUploads(uploads: List<WaitingItem>) =
        mutex.withLock { refusedUploads = refusedUploads + uploads }

    override suspend fun recordSpaces() = mutex.withLock { records.keys.map { it.space }.toSet() }

    override suspend fun people() = mutex.withLock { directories.keys.toSet() }

    override suspend fun onlyHere(space: RecordSpace) = mutex.withLock { onlyHereLocked(space) }

    private fun onlyHereLocked(space: RecordSpace) = OnlyHere(
        changes = items(marks, space).filter { it !in refused },
        turnedAway = items(marks, space).filter { it in refused } + items(dropped, space),
        blocked = items(dropped, space).toSet(),
        disowned = items(dropped, space).filter { it in refused }.toSet() +
            mediaNotes.map { WaitingItem(it, "") }.filter { it.key.space == space && it in refusedUploads },
        refusedUploads = refusedUploads.filter { it.key.space == space }.toSet(),
        media = mediaNotes.filter { it.space == space }.sortedWith(compareBy({ it.kind }, { it.id })).map { WaitingItem(it, "") },
    )

    private fun items(list: Map<RecordKey, String>, space: RecordSpace) =
        list.filterKeys { it.space == space && it in records }.map { (key, mark) -> WaitingItem(key, mark) }

    override suspend fun removePerson(
        personId: String, media: Set<RecordSpace>, accepted: Set<WaitingItem>, uploads: Set<WaitingItem>,
    ) = mutex.withLock {
        val own = RecordSpace(RecordOwner.Person, personId)
        require(own.personId == personId) { "Records saved with no account don't belong to a person." }
        require((media + uploads.map { it.key.space }).all { it.personId == personId }) {
            "These images belong to someone else."
        }
        fun belongs(space: RecordSpace) = space.personId == personId
        val stored = records.keys.map { it.space } + marks.keys.map { it.space } + states.keys + restoreIds.keys
        val spaces = media + stored.filter(::belongs) + own
        if (spaces.any { !accepted.containsAll(onlyHereLocked(it).records) }) return@withLock false
        records = records.filterKeys { !belongs(it.space) }
        marks = marks.filterKeys { !belongs(it.space) }
        dropped = dropped.filterKeys { !belongs(it.space) }
        mediaNotes = mediaNotes.filterNot { belongs(it.space) }.toSet()
        states.keys.removeAll(::belongs)
        restoreIds.keys.removeAll(::belongs)
        directories.remove(personId)
        removed = removed + spaces
        val replaced = uploads.map { it.key }.toSet()
        lost = lost.filterNot { it.key in replaced }.toSet() + uploads
        true
    }

    override suspend fun removals() = mutex.withLock { removed }

    override suspend fun removedUploads(space: RecordSpace) =
        mutex.withLock { lost.filter { it.key.space == space }.toSet() }

    override suspend fun removalDone(space: RecordSpace) = mutex.withLock {
        removed = removed - space
        lost = lost.filterNot { it.key.space == space }.toSet()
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
