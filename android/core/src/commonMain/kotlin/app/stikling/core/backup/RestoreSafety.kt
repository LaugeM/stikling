package app.stikling.core.backup

import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.select
import app.stikling.core.sync.RecordKinds

/** The same content kinds as BackupService.HasAnythingToSaveAsync. A tombstone counts too. */
suspend fun RecordStore.hasRestoreContent(collection: RecordSpace): Boolean {
    for (kind in RecordKinds.all.filter { it.isContent }) {
        var found = false
        // Don't retain the records in memory. An unreadable row must fail, not disappear.
        select<Unit>(collection, kind.name) { found = true; null }
        if (found) return true
    }
    return false
}

/** Nothing reaches the merge on cancel or on an unreadable source. An incomplete or unverified
 * published copy requires a separate, explicit decision; the safe default is always to retry. */
suspend fun <T> protectRestore(
    hasContent: suspend () -> Boolean,
    saveWholeCopy: suspend () -> Boolean,
    retryRatherThanSkip: suspend () -> Boolean,
    restore: suspend () -> T,
): T {
    if (hasContent()) {
        while (!saveWholeCopy()) {
            if (!retryRatherThanSkip()) break
        }
    }
    return restore()
}
