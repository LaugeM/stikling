package app.stikling.today

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.edits.SheetCopy
import app.stikling.edits.sheetOwner
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

/** Just the place of this person's answer; the name, date and current undo come from the reloaded local records. */
@Serializable
internal data class WaterReply(val day: LocalDate, val key: String, val until: LocalDate, val coming: Boolean, val index: Int,
    val ticket: app.stikling.core.today.WaterTicket? = null, val delayStamp: String? = null) {
    val plant: String get() = ticket?.plant ?: key.substringAfter(':').substringBefore(':')
}

// The last local answer supersedes all earlier replies for the plant, even if an old mark could become valid again.
internal fun latestWaterReplies(marks: List<WaterReply>): List<WaterReply> =
    marks.asReversed().distinctBy { it.day to it.plant }.asReversed()
internal fun replaceWaterReply(marks: List<WaterReply>, reply: WaterReply) =
    marks.filter { it.day == reply.day && it.plant != reply.plant } + reply

internal data class WaterPlace(val coming: Boolean, val index: Int)

@Composable
internal fun rememberWaterReplies(active: ActiveRecords?): MutableState<List<WaterReply>> = key(active?.sheetOwner) {
    if (active == null) remember { mutableStateOf(emptyList<WaterReply>()) } else {
        val token = rememberSaveable { UUID.randomUUID().toString() }
        val cache = LocalContext.current.cacheDir
        val copy = remember(token) { SheetCopy(SheetCopy.folder(cache, active.person), token) }
        rememberSaveable(saver = listSaver<MutableState<List<WaterReply>>, String>(
            save = { state -> copy.saveText("water", Json.encodeToString(state.value))?.let(::listOf).orEmpty() },
            restore = { saved -> mutableStateOf(saved.firstOrNull()?.let { copy.readText("water", it) }?.let {
                runCatching { latestWaterReplies(Json.decodeFromString<List<WaterReply>>(it)) }.getOrNull()
            }.orEmpty()) },
        )) { mutableStateOf(emptyList()) }
    }
}

/** Home.WaterRowIds: a postponed row stays in its own list, even when it was the last due row. */
@Composable
internal fun showWaterReplies(state: TodayUi): TodayUi {
    val ready = state as? TodayUi.Ready ?: return state
    val board = ready.buttons ?: return state
    val actions = LocalTodayButtons.current ?: return state
    if (!actions.owner.canLog || actions.waterReplies.isEmpty()) return state
    val matching = latestWaterReplies(actions.waterReplies).filter { it.day == board.targets.day }.mapNotNull { mark ->
        val ticket = mark.ticket
        if (ticket != null) {
            if (ticket.day != mark.day || (!ticket.watered && !actions.owner.canEdit) ||
                !ticket.stillApplies(board.recentWaterLogs, board.waterWaits)) return@mapNotNull null
            val row = board.possibleReplies[ticket.plant] ?: return@mapNotNull null
            val text = stringResource(waterAnswerLabel(ticket.form, ticket.watered))
            return@mapNotNull mark to row.copy(meta = text, alertMeta = null, description = "${row.name}, $text", answeredWater = ticket)
        }
        if (!actions.owner.canEdit) return@mapNotNull null
        val row = board.heldWater[mark.key] ?: return@mapNotNull null
        if (row.waterUndo?.until == mark.until && mark.delayStamp != null &&
            board.waterWaits.hasWaterReceipt(mark.key, mark.until, mark.delayStamp)) mark to row else null
    }
    if (matching.isEmpty()) return state
    val water = ready.todo.firstOrNull { it.key == "water" } ?: SectionUi("water", stringResource(R.string.today_water))
    val paused = matching.mapTo(mutableSetOf()) { it.second.key }
    fun rows(live: List<RowUi>, coming: Boolean): List<RowUi> {
        val saved = matching.filter { it.first.coming == coming }.sortedBy { it.first.index }
        val rows = live.filterNot { it.key in paused }.toMutableList()
        for ((mark, row) in saved) rows.add(mark.index.coerceIn(0, rows.size), row)
        return rows
    }
    val coming = rows(water.coming, true)
    val part = water.copy(rows = rows(water.rows, false), coming = coming,
        comingHeading = water.comingHeading ?: stringResource(R.string.today_coming_up).takeIf { coming.isNotEmpty() })
    val updated = ready.todo.toMutableList()
    val at = updated.indexOfFirst { it.key == "water" }
    if (at >= 0) updated[at] = part else {
        val after = updated.indexOfFirst { it.key in setOf("care", "changeWater", "photoRound", "stocktake", "promises") }
        updated.add(if (after < 0) updated.size else after, part)
    }
    return ready.copy(todo = updated)
}
