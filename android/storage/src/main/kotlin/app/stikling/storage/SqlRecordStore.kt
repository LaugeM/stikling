package app.stikling.storage

import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.PendingChange
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.ServerCopy
import app.stikling.core.storage.SignInStore
import app.stikling.core.storage.forSignIn
import app.stikling.core.storage.hasMedia
import app.stikling.core.storage.signedOutSource
import app.stikling.core.storage.storedUpdatedAt
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.SyncState
import app.stikling.storage.db.RecordDatabase
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone

/**
 * A [RecordStore] in a caller-owned SQLite database, through SQLDelight. Every write call is
 * one all-or-nothing transaction on the given dispatcher.
 */
class SqlRecordStore(
    database: RecordDatabase,
    dispatcher: CoroutineDispatcher,
) : SignInStore {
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

    override suspend fun find(key: RecordKey): RawRecord? = transactions.read { find(key) }

    override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
        transactions.read { list(space, kind) }

    override suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord? = transactions.write {
        find(key)?.let { original ->
            original.edit(edits).also { changed ->
                if (changed !== original) {
                    put(changed)
                    putMark(changed.key, newMark())
                }
            }
        }
    }

    override suspend fun moveSignedOut(target: RecordSpace, zone: TimeZone) = transactions.write {
        val source = target.signedOutSource()
        while (true) {
            val batch = firstRecords(source)
            if (batch.isEmpty()) break
            for (record in batch) {
                val key = record.key
                val current = find(key.copy(space = target))
                record.forSignIn(target, current, zone)?.let {
                    put(it)
                    putMark(it.key, newMark())
                }
                deleteRaw(key)
                if (key.hasMedia) putMark(key, newMark()) else deleteMark(key)
            }
        }
    }

    override suspend fun saveLocal(records: List<RawRecord>) = transactions.write {
        requireOneSpace(records.map { it.key.space })
        records.forEach {
            put(it)
            putMark(it.key, newMark())
        }
    }

    override suspend fun saveFromServer(copies: List<ServerCopy>): Set<RecordKey> =
        withPullLock { applyCopies(copies) }

    private suspend fun applyCopies(copies: List<ServerCopy>): Set<RecordKey> = transactions.write {
        requireOneSpace(copies.map { it.record.key.space })
        val written = mutableSetOf<RecordKey>()
        for (copy in copies) {
            if (storedUpdatedAt(find(copy.record.key)) == copy.expectedUpdatedAt) {
                put(copy.record)
                deleteMark(copy.record.key)
                written += copy.record.key
            }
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

    override suspend fun markSent(sent: List<PendingChange>) = transactions.write {
        requireOneSpace(sent.map { it.key.space })
        sent.forEach { deleteMarkIfMark(it.key, it.mark) }
    }

    private fun requireOneSpace(spaces: List<RecordSpace>) {
        val first = spaces.firstOrNull() ?: return
        require(spaces.all { it == first }) { "One call works in a single record space." }
    }

    private fun newMark(): String = Uuid.random().toString()
}
