package app.stikling.core.backup

import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.select
import app.stikling.core.sync.RecordKinds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The same content kinds as BackupService.HasAnythingToSaveAsync. A tombstone counts too. */
suspend fun RecordStore.hasRestoreContent(collection: RecordSpace): Boolean {
    for (kind in RecordKinds.all.filter { it.isContent }) {
        var found = false
        // An unreadable row is a reason to try a safety copy, never evidence of an empty collection.
        try {
            select<Unit>(collection, kind.name) { found = true; null }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return true
        }
        if (found) return true
    }
    return false
}

/** Only failures making or verifying the safety copy can be skipped. Cancellation, the
 * decision itself and the actual restore are outside that recovery path. */
suspend fun <T> protectRestore(
    hasContent: suspend () -> Boolean,
    saveWholeCopy: suspend () -> Boolean,
    retryRatherThanSkip: suspend () -> Boolean,
    restore: suspend () -> T,
): T {
    if (hasContent()) {
        while (true) {
            val saved = try {
                saveWholeCopy()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            currentCoroutineContext().ensureActive()
            if (saved || !retryRatherThanSkip()) break
        }
    }
    return restore()
}
