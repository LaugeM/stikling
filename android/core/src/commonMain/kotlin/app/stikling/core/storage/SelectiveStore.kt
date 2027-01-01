package app.stikling.core.storage

import app.stikling.core.sync.guid

/**
 * What a store can do beyond [RecordStore] so a screen doesn't read a whole large collection again.
 * Use the functions on [RecordStore] below, which work with every store. A store that wraps another
 * one without being selective itself is always read through its own [RecordStore.list].
 */
interface SelectiveStore {
    /** The records with this subjectId, in id order. */
    suspend fun forSubject(space: RecordSpace, kind: String, id: String): List<RawRecord>

    /** Reads matching subjects in record id order. The subject ids are canonical GUIDs. */
    suspend fun <T : Any> selectSubjects(
        space: RecordSpace, kind: String, subjects: Set<String>, read: (RawRecord) -> T?,
    ): List<T> = select(space, kind, null) { if (it.data.subjectId() in subjects) read(it) else null }

    /**
     * What [read] makes of each record of the kind, tombstones included, in id order, without holding every
     * record at once. With [mentioning], a record id in lower case, only the ones with that id in their text.
     */
    suspend fun <T : Any> select(space: RecordSpace, kind: String, mentioning: String?, read: (RawRecord) -> T?): List<T>

    /**
     * What was written to the kind after the version [since], or every record when [since] is null or too long
     * ago to tell. Versions count the writes of this one store object, and start over with the next.
     */
    suspend fun <T : Any> changes(space: RecordSpace, kind: String, since: Long?, read: (RawRecord) -> T): RecordChanges<T>

    /** How many changes of these kinds are waiting, excluding those blocked by the role. */
    suspend fun countPending(space: RecordSpace, kinds: Set<String>): Int
}

/** [ids] are the records that were written or removed, or null when [rows] is every record there is. */
class RecordChanges<T>(val version: Long, val ids: Set<String>?, val rows: List<T>)

/** Every record of the kind that [read] doesn't leave out, in id order. */
suspend fun <T : Any> RecordStore.select(space: RecordSpace, kind: String, read: (RawRecord) -> T?): List<T> =
    if (this is SelectiveStore) select(space, kind, null, read) else list(space, kind).mapNotNull(read)

/**
 * The records with this id somewhere in them, in id order. A store that can't search gives every record of the
 * kind, so the caller still checks the field it means.
 */
suspend fun RecordStore.mentioning(space: RecordSpace, kind: String, id: String): List<RawRecord> =
    if (this is SelectiveStore) select(space, kind, id) { it } else list(space, kind)

/** Only records whose subjectId matches. Other references to the id do not count. */
suspend fun RecordStore.forSubject(space: RecordSpace, kind: String, id: String): List<RawRecord> {
    if (this is SelectiveStore) return forSubject(space, kind, id)
    val subject = guid(id) ?: return emptyList()
    return list(space, kind).filter { it.data.subjectId() == subject }
}

/** Read several subjects together, even when the store can only list the whole kind. */
suspend fun <T : Any> RecordStore.selectSubjects(
    space: RecordSpace, kind: String, ids: Set<String>, read: (RawRecord) -> T?,
): List<T> {
    val subjects = ids.mapNotNullTo(mutableSetOf(), ::guid)
    if (subjects.isEmpty()) return emptyList()
    if (this is SelectiveStore) return selectSubjects(space, kind, subjects, read)
    return list(space, kind).mapNotNull { if (it.data.subjectId() in subjects) read(it) else null }
}

suspend fun RecordStore.countPending(space: RecordSpace, kinds: Set<String>): Int {
    if (this is SelectiveStore) return countPending(space, kinds)
    var after: RecordKey? = null
    var count = 0
    do {
        val batch = pending(space, kinds, 100, after)
        count += batch.count { !it.blocked }
        after = batch.lastOrNull()?.key
    } while (batch.size == 100)
    return count
}
