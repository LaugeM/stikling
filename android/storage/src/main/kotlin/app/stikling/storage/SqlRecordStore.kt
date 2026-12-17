package app.stikling.storage

import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.PendingChange
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.ServerCopy
import app.stikling.core.storage.storedUpdatedAt
import app.stikling.storage.db.RecordDatabase
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineDispatcher

/**
 * A [RecordStore] in a caller-owned SQLite database, through SQLDelight. Every write call is
 * one all-or-nothing transaction on the given dispatcher.
 */
class SqlRecordStore(
    database: RecordDatabase,
    dispatcher: CoroutineDispatcher,
) : RecordStore {

    private val transactions = RecordTransactions(database, dispatcher)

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

    override suspend fun saveLocal(records: List<RawRecord>) = transactions.write {
        requireOneSpace(records.map { it.key.space })
        records.forEach {
            put(it)
            putMark(it.key, newMark())
        }
    }

    override suspend fun saveFromServer(copies: List<ServerCopy>): Set<RecordKey> = transactions.write {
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
