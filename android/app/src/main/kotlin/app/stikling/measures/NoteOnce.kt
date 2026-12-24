package app.stikling.measures

import app.stikling.core.measurements.isNoteSaved
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import java.util.UUID
import kotlinx.datetime.LocalDate

/**
 * The writes of a note sheet whose entry gets the id [id], which the sheet keeps with what is typed. Nothing when it is
 * saved already. If it was changed after it was saved and before the app was stopped, it is an entry of its own, with an
 * id made from [typed], so that one is also saved only once.
 */
internal suspend fun RecordStore.noteOnce(
    context: WriteContext, id: String, typed: String, day: LocalDate, plan: (WriteContext) -> List<RecordWrite>,
): List<RecordWrite> {
    fun planned(entry: String): List<RecordWrite> {
        val ids = generateSequence(entry) { context.newId() }.iterator()
        return plan(context.copy(newId = ids::next))
    }
    suspend fun stored(entry: String) = find(RecordKey(context.space, "timeline", entry))
    val before = stored(id) ?: return planned(id)
    if (isNoteSaved(before, planned(id), list(context.space, "measurements"), day, context)) return emptyList()
    val own = UUID.nameUUIDFromBytes("$id|$typed".encodeToByteArray()).toString()
    return if (stored(own) == null) planned(own) else emptyList()
}
