package app.stikling.storage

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
    isCurrent: () -> Boolean, saved: () -> Unit, gone: () -> Exception, build: suspend () -> Pair<List<RecordWrite>, T>,
): Pair<List<RecordWrite>, T> {
    val result = withPullLock {
        check(isCurrent()) { "The collection was closed." }
        val result = build()
        val changed = linkedMapOf<RecordKey, RawRecord>()
        for (write in result.first) when (write) {
            is RecordWrite.New -> changed[write.record.key] = write.record
            is RecordWrite.Edit -> {
                val base = changed[write.key] ?: find(write.key) ?: throw gone()
                changed[write.key] = base.editToSave(write.edits)
            }
        }
        check(isCurrent()) { "The collection was closed." }
        if (changed.isNotEmpty()) saveLocal(changed.values.toList())
        result
    }
    if (result.first.isNotEmpty()) saved()
    return result
}
