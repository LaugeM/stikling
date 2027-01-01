package app.stikling.core.edits

import app.stikling.core.care.NotLoggedStretch
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.model.storedWateringGaps
import app.stikling.core.plantform.formStamp
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.storage.isWebField
import app.stikling.core.storage.setEdits
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.sync.nextUpdatedPast
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

/** PlantDetail.NewestNotLogged: newest end, then newest start, not the last stored list element. */
fun newestNotLogged(stretches: List<NotLoggedStretch>) =
    stretches.maxWithOrNull(compareBy({ it.to }, { it.from }))

enum class NotLoggedResult { Saved, Unchanged, Changed, Denied, Invalid }

/** Edit the pair of days that was shown, never an array index or whichever stretch now happens to be newest. */
object NotLoggedEdits {
    /** Caller holds the pull lock. [commit] also checks the exact raw row and the active editor inside the transaction. */
    suspend fun change(
        key: RecordKey, opened: NotLoggedStretch, wanted: NotLoggedStretch, context: WriteContext,
        canEdit: () -> Boolean, find: suspend (RecordKey) -> RawRecord?,
        commit: suspend (RawRecord, RawRecord, () -> Unit) -> Unit,
    ): NotLoggedResult {
        require(key.kind == "plants" && key.space == context.space)
        if (!canEdit()) return NotLoggedResult.Denied
        val today = context.now.toLocalDateTime(context.zone).date
        if (!fits(wanted, today)) return NotLoggedResult.Invalid
        val row = find(key) ?: return NotLoggedResult.Changed
        if (!canEdit()) return NotLoggedResult.Denied
        // Storage indexes exact "id"; C# uses the last matching spelling ("Id" can come later).
        val wireId = (row.data.webField("id") as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (row.key != key || guid(wireId) != key.id || !row.isLiveForLinks()) return NotLoggedResult.Changed
        val plant = RecordReader(context.zone).decode<Plant>(row.data) ?: return NotLoggedResult.Changed
        if (plant.id != key.id || opened !in plant.notLogged) return NotLoggedResult.Changed
        if (opened == wanted) return NotLoggedResult.Unchanged

        val base = EditBase.of(row, row, EditAnswers(), context).row
        val raw = storedWateringGaps(base.data.webField("notLogged"))
        check(raw.size == plant.notLogged.size)
        val rows = plant.notLogged.zip(raw) { days, obj -> days to obj.jsonObject }
        // Web coalesces equal date pairs. Keep extension fields of BOTH rows when the edit lands on
        // another pair. If a later client put incompatible data on them, refuse rather than lose it.
        val extensions = linkedMapOf<String, JsonElement>()
        for ((_, obj) in rows.filter { it.first == opened || it.first == wanted }) {
            for ((name, value) in obj) {
                if (name.isWebField("from") || name.isWebField("to")) continue
                if (name in extensions && extensions[name] != value) return NotLoggedResult.Changed
                extensions[name] = value
            }
        }
        val changed = JsonObject(extensions + ("from" to JsonPrimitive(wanted.from.toString())) +
            ("to" to JsonPrimitive(wanted.to.toString())))
        val kept = rows.filterNot { it.first == opened || it.first == wanted }
        val sorted = (kept + (wanted to changed)).sortedWith(compareBy({ it.first.from }, { it.first.to }))
        val stamp = formStamp(nextUpdatedPast(base.data, context.now, context.zone))
        val written = base.editToSave(base.data.setEdits("notLogged", JsonArray(sorted.map { it.second })) +
            base.data.setEdits("updatedAt", JsonPrimitive(stamp)))
        if (!canEdit()) return NotLoggedResult.Denied
        commit(row, written) { check(canEdit()) { "The collection or permission changed." } }
        return NotLoggedResult.Saved
    }

    fun fits(days: NotLoggedStretch, today: LocalDate): Boolean = days.from < days.to && days.to <= today
}
