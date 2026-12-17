package app.stikling.core.storage

import app.stikling.core.storage.db.RecordDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Record transactions for a caller-owned SQLite driver and dispatcher. */
class SqlRecordTransactions(
    private val database: RecordDatabase,
    private val dispatcher: CoroutineDispatcher,
) : RecordTransactions {
    private val access = Mutex()

    override suspend fun <T> read(action: RecordReader.() -> T): T = access.withLock {
        withContext(dispatcher) {
            database.transactionWithResult { Reader(database).action() }
        }
    }

    override suspend fun <T> write(action: RecordWriter.() -> T): T = access.withLock {
        withContext(dispatcher) {
            database.transactionWithResult { Writer(database).action() }
        }
    }

    private open class Reader(database: RecordDatabase) : RecordReader {
        protected val queries = database.rawRecordsQueries

        override fun find(key: RecordKey): RawRecord? =
            queries.selectRaw(key.space.owner.storedKey, key.space.id, key.kind, key.id)
                .executeAsOneOrNull()?.let { checked(key, it) }

        override fun list(space: RecordSpace, kind: String): List<RawRecord> =
            queries.selectKind(space.owner.storedKey, space.id, kind).executeAsList().map {
                checked(RecordKey(space, kind, it.record_id), it.body)
            }

        private fun checked(key: RecordKey, json: String): RawRecord =
            RawRecord.read(key.space, key.kind, json).also {
                check(it.key == key) { "A stored record does not match its key." }
            }
    }

    private class Writer(database: RecordDatabase) : Reader(database), RecordWriter {
        override fun put(record: RawRecord) {
            val (space, kind, id) = record.key
            queries.putRaw(space.owner.storedKey, space.id, kind, id, record.json)
        }
    }
}

private val RecordOwner.storedKey
    get() = when (this) {
        RecordOwner.Collection -> "collection"
        RecordOwner.Person -> "person"
    }
