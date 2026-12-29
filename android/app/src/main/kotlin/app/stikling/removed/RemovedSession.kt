package app.stikling.removed

import app.stikling.ActiveRecords
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.tidy.*
import app.stikling.core.today.RecordWrite
import app.stikling.storage.RestoreCleanupException
import kotlin.time.Clock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** The records are committed. If mediaPending, their staged upload still needs to be installed. */
internal data class RemovedRestored(val row: RemovedPageRow, val mediaPending: Boolean = false)

/** The receipt already used by backup restore makes the changes to the rows and upload list
 * recoverable together, including if Android stops the process. No new data format is needed. */
internal class RemovedSession(
    private val store: RecordStore, private val media: MediaStore, val active: ActiveRecords,
    private val current: () -> ActiveRecords?, private val clock: Clock, private val zone: TimeZone,
) {
    private val space = active.space
    private fun checkAccess() = check(active.canEdit && current() == active)

    suspend fun load(labels: RemovedPageLabels): RemovedPage {
        checkAccess()
        return RemovedPageLoader(store, media, space).load(CollectionRole.Editor, clock.now(), zone, labels)
            .also { checkAccess() }
    }

    /** Photo restores run with sync paused. A different removal of the same id is not consent to restore it. */
    suspend fun restore(shown: RemovedPageRow, labels: RemovedPageLabels): RemovedRestored? {
        checkAccess()
        return media.withSpaceLock(space) {
            store.withPullLock {
                checkAccess()
                val now = clock.now()
                val rows = mutableMapOf<String, List<RawRecord>>()
                // Both the fresh eligibility check and the prepared edits see the same inputs.
                val snapshot = object : RecordStore by store {
                    override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
                        rows.getOrPut(kind) { store.list(space, kind) }
                }
                val loader = RemovedPageLoader(snapshot, media, space)
                val row = loader.load(CollectionRole.Editor, now, zone, labels).sections
                    .flatMap { it.rows }.firstOrNull {
                        val a = it.item
                        val b = shown.item
                        val nowOwner = a.owner
                        val shownOwner = b.owner
                        // A live owner needs no restoring only when sync has no hidden deletion.
                        // Otherwise require consent to the same visible removal of the owner;
                        // a fresh tap cannot restore just the child into a still-deleted owner.
                        val ownerFullyBack = nowOwner?.isRemoved != true && it.ownerRemovalSpellings?.sync == null
                        val ownerRemovalShown = nowOwner?.isRemoved == true && shownOwner?.isRemoved == true &&
                            nowOwner.removedAt != null && nowOwner.removedAt == shownOwner.removedAt &&
                            it.ownerRemovalSpellings == shown.ownerRemovalSpellings
                        a.kind == b.kind && a.id == b.id && a.removedAt == b.removedAt &&
                            it.removalSpellings == shown.removalSpellings &&
                            nowOwner?.id == shownOwner?.id && nowOwner?.type == shownOwner?.type &&
                            (ownerFullyBack || ownerRemovalShown)
                    } ?: return@withPullLock null
                val result = loader.preparePutBack(row.item, CollectionRole.Editor, active.personId, now, zone)
                if (!result.putBack || result.writes.isEmpty()) return@withPullLock null
                val originals = rows.values.flatten().associateBy { it.key }
                val records = result.writes.map { write ->
                    require(write is RecordWrite.Edit)
                    originals.getValue(write.key).editToSave(write.edits)
                }
                val caller = currentCoroutineContext()
                caller.ensureActive()
                fun guard() { caller.ensureActive(); checkAccess() }
                var committed = false
                val mediaPending = try {
                    withContext(NonCancellable) {
                        if (result.queueUpload.isEmpty()) {
                            store.saveRestore(records, originals, null, ::guard)
                        } else media.duringRestore(space) { batch ->
                            for (id in result.queueUpload) { guard(); media.queuePhotoUpload(space, id) }
                            media.flushRestore(space)
                            store.saveRestore(records, originals, batch, ::guard)
                            committed = true
                        }
                    }
                    false
                } catch (e: RestoreCleanupException) {
                    // Only report *this* restore as complete when its SQLite receipt committed.
                    // FileMediaStore preserves that receipt and installs the staged upload on
                    // reopening. A failed earlier cleanup or a failed transaction is not success.
                    if (!committed) throw e
                    true
                }
                RemovedRestored(row, mediaPending)
            }
        }
    }
}
