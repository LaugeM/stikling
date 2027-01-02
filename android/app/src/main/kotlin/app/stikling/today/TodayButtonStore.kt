package app.stikling.today

import app.stikling.ActiveRecords
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import app.stikling.storage.saveWrites
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** Always read permissions and the actual reminder again inside the same lock as the local SQLite transaction. */
internal class TodayButtonStore(
    private val store: RecordStore, private val owner: ActiveRecords, private val current: () -> ActiveRecords?,
    private val saved: () -> Unit, private val clock: Clock = Clock.System, private val zone: TimeZone = TimeZone.currentSystemDefault(),
    private val newId: () -> String = { Uuid.random().toString() }, private val language: String = "en",
) {
    suspend fun perform(day: LocalDate, action: BoardAction): Int = performWithReceipt(day, action).first

    suspend fun performWithReceipt(day: LocalDate, action: BoardAction): Triple<Int, WaterTicket?, BoardAction.UndoWaterDelay?> {
        fun allowed() = current()?.let { it == owner && (if (action.isCareLogAction()) it.canLog else it.canEdit) } == true
        return store.saveWrites(::allowed, saved) {
            val ctx = WriteContext(owner.space, clock.now(), zone, owner.personId, newId)
            val writes = planTodayButton(store, owner.person, day, action, owner.role ?: CollectionRole.Editor, ctx, language)
            writes to Triple(writes.size, (action as? BoardAction.AnswerWater)?.receipt(day, writes),
                (action as? BoardAction.Delay)?.waterDelayReceipt(writes))
        }.second
    }
}
