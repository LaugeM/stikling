package app.stikling.core.storage

import kotlin.concurrent.Volatile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone

/**
 * Keeps the decoded records of one collection, so reading them again only decodes what was written since. Each read
 * asks the store what has changed, so the answer is never older than the last write or sync. Another collection,
 * time zone or store starts from nothing. A store that can't tell what has changed is read in full every time.
 */
class ReadRecords(private val skipUnreadable: Boolean = true) {
    private class Row(val id: String, val value: Any?, val unreadable: Boolean)

    private class Kind(val version: Long, val rows: List<Row>) {
        val values = rows.mapNotNull { it.value }
        val unreadable = rows.count { it.unreadable }
    }

    private class Held(val store: RecordStore, val space: RecordSpace, val zone: TimeZone) {
        val kinds = mutableMapOf<String, Kind>()
    }

    internal class Result<T>(val values: List<T>, val unreadable: Int)

    private val lock = Mutex()

    @Volatile
    private var held: Held? = null

    /** Lets go of everything, for instance when the phone is short of memory. */
    fun clear() {
        held = null
    }

    /**
     * What [decode] makes of the kind's records in id order. It returns null for a record to leave out. One it fails
     * on with an IllegalArgumentException is left out and counted unless [skipUnreadable] is false.
     * A kind must always be read with the same [decode].
     */
    internal suspend fun <T : Any> read(
        store: RecordStore, space: RecordSpace, zone: TimeZone, kind: String, decode: (RawRecord) -> T?,
    ): Result<T> {
        fun row(record: RawRecord) = try {
            Row(record.key.id, decode(record), false)
        } catch (e: IllegalArgumentException) {
            if (!skipUnreadable) throw e
            Row(record.key.id, null, true)
        }
        if (store !is SelectiveStore) return result(Kind(0, store.list(space, kind).map(::row)))
        return lock.withLock {
            val here = held?.takeIf { it.store === store && it.space == space && it.zone == zone }
                ?: Held(store, space, zone).also { held = it }
            val before = here.kinds[kind]
            val changes = store.changes(space, kind, before?.version, ::row)
            val ids = changes.ids
            val now = when {
                before == null || ids == null -> Kind(changes.version, changes.rows.filter { it.counts })
                ids.isEmpty() -> before
                else -> Kind(
                    changes.version,
                    (before.rows.filter { it.id !in ids } + changes.rows.filter { it.counts }).sortedBy { it.id },
                )
            }
            here.kinds[kind] = now
            result(now)
        }
    }

    private val Row.counts get() = value != null || unreadable

    // The kind is always read with the same decode, so its values are what that returns.
    @Suppress("UNCHECKED_CAST")
    private fun <T> result(kind: Kind) = Result(kind.values as List<T>, kind.unreadable)
}
