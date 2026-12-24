package app.stikling.today

import app.stikling.ActiveRecords
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.timeline.HistoryWrites
import app.stikling.core.timeline.answerComingBack
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.today.dataAsRead
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull

/**
 * Saves the answer to a note that came back. It reads the note as it is stored now, under the pull lock,
 * so a change another device made to it stays. It holds no Android and no texts.
 */
internal class ComingBackSession(
    private val store: RecordStore,
    private val active: ActiveRecords,
    private val clock: Clock,
    private val zone: TimeZone,
    private val danish: Boolean,
    private val isCurrent: () -> Boolean,
    private val saved: () -> Unit,
) {
    /**
     * Done, or "Again next year" when [again], for the day Today showed. True when the note is not there
     * any more, and then nothing is written. Nothing is written either when it no longer waits for that day.
     */
    suspend fun answer(id: String, shown: LocalDate, again: Boolean): Boolean {
        var wrote = false
        val gone = store.withPullLock {
            check(active.canLog && isCurrent()) { "The collection was closed." }
            val row = store.find(RecordKey(active.space, RecordKinds.timeline.name, id))
            val deleted = row?.dataAsRead()?.get("deletedAt")
            if (row == null || deleted != null && deleted !is JsonNull) return@withPullLock true
            val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
            val context = WriteContext(
                active.space, clock.now(), zone, createdBy = active.personId, newId = { Uuid.random().toString() },
            )
            for (write in HistoryWrites(context, role, danish).answerComingBack(row, zone, shown, again)) {
                check(write is RecordWrite.Edit)
                checkNotNull(store.edit(write.key, write.edits))
                wrote = true
            }
            false
        }
        if (wrote) saved()
        return gone
    }
}
