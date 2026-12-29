package app.stikling.removed

import app.stikling.ActiveRecords
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
import app.stikling.core.tidy.*
import app.stikling.core.today.RecordWrite
import app.stikling.storage.RestoreCleanupException
import kotlin.time.Clock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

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

    /** Called with sync paused. A different removal of the same id is not consent to restore it. */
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
                        // A live owner needs no restoring. If it is gone now, only undo exactly
                        // the removal shown with the old row, never a later removal of its owner.
                        a.kind == b.kind && a.id == b.id && a.removedAt == b.removedAt &&
                            nowOwner?.id == shownOwner?.id && nowOwner?.type == shownOwner?.type &&
                            (nowOwner?.isRemoved != true ||
                                (shownOwner?.isRemoved == true && nowOwner.removedAt != null &&
                                    nowOwner.removedAt == shownOwner.removedAt))
                    } ?: return@withPullLock null
                val result = loader.preparePutBack(row.item, CollectionRole.Editor, active.personId, now, zone)
                if (!result.putBack || result.writes.isEmpty()) return@withPullLock null
                val originals = rows.values.flatten().associateBy { it.key }
                val records = result.writes.map { write ->
                    require(write is RecordWrite.Edit)
                    val before = originals.getValue(write.key)
                    val edited = before.edit(write.edits)
                    // The web reads names ignoring case; sync reads exactly updatedAt and deletedAt.
                    // Keep the new stamp ahead of both independently clamped previous timestamps.
                    val effective = edited.data.entries.last { it.key.equals("updatedAt", true) }
                    val effectiveStamp = kotlin.time.Instant.parse(effective.value.jsonPrimitive.content)
                    val exact = RecordStamp.read(before.json, zone)?.updatedAt?.let { SyncRules.nextUpdatedAt(it, now) }
                    val stamp = JsonPrimitive(RecordStamp.text(maxOf(exact ?: effectiveStamp, effectiveStamp)))
                    edited.edit(listOf(
                        JsonEdit.Set(listOf(JsonStep.Field(effective.key)), stamp),
                        JsonEdit.Set(listOf(JsonStep.Field("updatedAt")), stamp),
                        JsonEdit.Set(listOf(JsonStep.Field("deletedAt")), JsonNull),
                    ))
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
