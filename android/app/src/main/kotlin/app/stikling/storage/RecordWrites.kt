package app.stikling.storage

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.RecordWrite

/**
 * Builds the writes from what is stored now and saves them in one transaction, under the pull lock and only while the same
 * sign-in and collection are open. A failure leaves nothing half done, so it can simply be tried again. [gone] is what is
 * thrown when a record that was going to be changed isn't stored any more.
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
                changed[write.key] = base.edit(write.edits)
            }
        }
        check(isCurrent()) { "The collection was closed." }
        if (changed.isNotEmpty()) saveLocal(changed.values.toList())
        result
    }
    if (result.first.isNotEmpty()) saved()
    return result
}
