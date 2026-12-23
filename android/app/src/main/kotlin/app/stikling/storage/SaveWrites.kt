package app.stikling.storage

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.RecordWrite
import kotlin.coroutines.cancellation.CancellationException

/**
 * Builds the writes from what is stored now and saves each record space in one transaction, under the lock the pulls take, so a
 * failure leaves nothing half done there and the person can simply try again. It fails when the sign-in or the collection is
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
                changed[write.key] = base.edit(write.edits)
            }
        }
        check(isCurrent()) { "The collection was closed." }
        // saveLocal takes one space a call. The collection's records go first and decide whether the write
        // failed: a person's preference written along with them must not make a saved record look unsaved.
        val spaces = changed.values.groupBy { it.key.space }.values
            .sortedBy { it.first().key.space.owner != RecordOwner.Collection }
        for ((index, records) in spaces.withIndex()) try {
            saveLocal(records)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (index == 0) throw error
        }
        result
    }
    if (result.first.isNotEmpty()) saved()
    return result
}
