package app.stikling.core.storage

interface RecordReader {
    fun find(key: RecordKey): RawRecord?

    /** Returns the requested space and kind only, including tombstones, in id order. */
    fun list(space: RecordSpace, kind: String): List<RawRecord>
}

interface RecordWriter : RecordReader {
    /** Replace one raw snapshot without stamping it or filtering its data. */
    fun put(record: RawRecord)
}

/**
 * Platform storage boundary. The receiver is valid only inside the call. A write is one
 * all-or-nothing transaction: reads see its earlier writes, and if the action throws,
 * none of its writes may commit. Writes must be serializable with respect to one another,
 * including reads used to decide what to write. A disk adapter handles dispatcher confinement.
 */
interface RecordTransactions {
    suspend fun <T> read(action: RecordReader.() -> T): T
    suspend fun <T> write(action: RecordWriter.() -> T): T
}

/** Stores opaque records. Sync, conflict resolution, timestamps and outbox ownership are separate. */
class RawRecordStore(private val transactions: RecordTransactions) {
    suspend fun find(key: RecordKey): RawRecord? = transactions.read { find(key) }

    suspend fun list(space: RecordSpace, kind: String): List<RawRecord> = transactions.read { list(space, kind) }

    suspend fun put(record: RawRecord) = transactions.write { put(record) }

    suspend fun putAll(records: Iterable<RawRecord>) = transactions.write {
        records.forEach { put(it) }
    }

    /**
     * Read, edit and write inside one transaction, so two edits to different fields don't
     * lose one another's changes. Returns null without writing when the record is missing.
     */
    suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord? = transactions.write {
        find(key)?.let { original ->
            original.edit(edits).also { changed ->
                if (changed !== original) put(changed)
            }
        }
    }
}
