package app.stikling.storage

import app.stikling.core.storage.KindSnapshot
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.RecordWrite

/**
 * Builds the writes from what is stored now and saves them in one transaction, under the lock the pulls take, so a
 * failure leaves nothing half done and the person can simply try again. It fails when the sign-in or the collection is
 * another one by then, and with [gone] when a record to change is no longer stored.
 */
internal suspend fun <T> RecordStore.saveWrites(
    isCurrent: () -> Boolean, saved: () -> Unit, gone: () -> Exception = ::IllegalStateException,
    build: suspend () -> Pair<List<RecordWrite>, T>,
): Pair<List<RecordWrite>, T> {
    val result = saveWrites(
        checkCurrent = { check(isCurrent()) { "The collection was closed." } },
        gone = gone, persist = ::saveLocal, build = build,
    )
    if (result.first.isNotEmpty()) saved()
    return result
}

/**
 * Bulk edit under the caller's pull lock. Materialise on the exact input rows rather than opening one
 * SQLite transaction per record. The store compares the entire inventory again inside the single commit.
 */
internal suspend fun RecordStore.saveWrites(source: KindSnapshot, edits: List<RecordWrite.Edit>, checkActive: () -> Unit): Boolean {
    return saveCheckedEdits(source, source.materialize(edits), checkActive)
}

/** Photos place their images before the same transaction and notify sync after releasing the media lock. */
internal suspend fun <T> RecordStore.saveWrites(
    checkCurrent: () -> Unit, gone: () -> Exception, persist: suspend (List<RawRecord>) -> Unit,
    build: suspend () -> Pair<List<RecordWrite>, T>,
): Pair<List<RecordWrite>, T> = withPullLock {
    checkCurrent()
    val result = build()
    val changed = recordsForWrites(result.first, gone)
    checkCurrent()
    if (changed.isNotEmpty()) persist(changed)
    result
}

/** Photo saves also use this step under the pull lock, before placing images and saving the records together. */
internal suspend fun RecordStore.recordsForWrites(writes: List<RecordWrite>, gone: () -> Exception): List<RawRecord> {
    val changed = linkedMapOf<RecordKey, RawRecord>()
    for (write in writes) when (write) {
        is RecordWrite.New -> changed[write.record.key] = write.record
        is RecordWrite.Edit -> {
            val base = changed[write.key] ?: find(write.key) ?: throw gone()
            changed[write.key] = base.editToSave(write.edits)
        }
    }
    return changed.values.toList()
}
