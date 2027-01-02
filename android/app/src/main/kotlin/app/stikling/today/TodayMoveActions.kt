package app.stikling.today

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.rooms.RoomMoveReceipt
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.UpdateTrend
import app.stikling.rooms.PlaceEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** Which part of Today a line belongs under, since the bring-in list and the Look again rows share one state. */
internal enum class MoveMessageWhere { BringIn, Trend }

/** What the plants to bring in are doing, and what the last move said. */
internal data class SeasonMoveState(
    val busy: Boolean = false,
    /** The line under the list, already worded. */
    val message: String? = null,
    /** Set when the line says something went wrong. */
    val error: Boolean = false,
    /** The section the line belongs under. */
    val messageWhere: MoveMessageWhere = MoveMessageWhere.BringIn,
    /** The plants that came in from outside and still wait for Quarantine or Checked. */
    val cameIn: List<String> = emptyList(),
    /** The room picked for the list, as the picker has it. */
    val entry: PlaceEntry = PlaceEntry(),
    /** Kept so the move can be undone, as on the room map. */
    val receipts: List<RoomMoveReceipt> = emptyList(),
)

/**
 * The writes of the plants to bring in and of how a problem is looking, from Today. Both go through the writes
 * the room map and the problem's page already use. It is kept apart from [TodayButtonActions] since it changes
 * the collection's plants and problems rather than a reminder.
 */
internal interface TodayMoveActions {
    val owner: ActiveRecords
    val state: SeasonMoveState
    fun pick(entry: PlaceEntry)
    fun dismiss()
    /** Moves [ids] to the room picked for the list: one plant, or the whole list. */
    fun move(ids: List<String>)
    fun undoMove()
    /** Quarantine, or a check for pests, on the plants that came in. */
    fun inspect(quarantine: Boolean)
    fun dropCameIn()
    /** How the problem looks, added to its history as its page's form does. */
    fun trend(problemId: String, trend: UpdateTrend)
}

internal val LocalTodayMoves = compositionLocalOf<TodayMoveActions?> { null }

@Composable
internal fun rememberTodayMoves(app: StiklingApplication, active: ActiveRecords?, reload: () -> Unit): TodayMoveActions? {
    val scope = rememberCoroutineScope()
    val onReload by rememberUpdatedState(reload)
    val resources = LocalContext.current.resources
    return remember(active) { active?.let { TodayMoveActionsImpl(app, it, resources, scope) { onReload() } } }
}

private class TodayMoveActionsImpl(
    private val app: StiklingApplication, override val owner: ActiveRecords, private val resources: Resources,
    private val scope: CoroutineScope, private val reload: () -> Unit,
) : TodayMoveActions {
    override var state by mutableStateOf(SeasonMoveState())

    override fun pick(entry: PlaceEntry) { state = state.copy(entry = entry) }

    override fun dismiss() { state = state.copy(message = null, error = false, receipts = emptyList()) }

    private fun session(store: RecordStore) = BringInSession(
        store, owner, resources.getString(R.string.today_language), app.todayClock, TimeZone.currentSystemDefault(),
        { app.sync.state.value.active == owner }, { app.sync.localWrite(owner) },
    )

    /** Runs one write off the main thread. The state as it was when the tap landed is where the answer goes. */
    private fun start(build: suspend () -> SeasonMoveState) {
        if (state.busy || app.sync.state.value.active != owner) return
        val before = state
        state = before.copy(busy = true, message = null, error = false)
        scope.launch {
            val next = try {
                withContext(Dispatchers.IO) { build() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                before.copy(message = resources.getString(R.string.problems_app_save_failed), error = true)
            }
            if (app.sync.state.value.active != owner) return@launch
            state = next
            reload()
        }
    }

    override fun move(ids: List<String>) {
        if (ids.isEmpty()) return
        val (entry, receipts) = state.entry to state.receipts
        val waiting = state.cameIn
        val room = entry.place?.trim()
        if (room.isNullOrEmpty()) {
            state = state.copy(message = resources.getString(R.string.today_bring_in_pick), error = false)
            return
        }
        start {
            val moved = session(app.records.open()).move(ids, room)
            val names = resources.getQuantityString(R.plurals.today_plants, moved.moved, moved.moved)
            SeasonMoveState(
                message = listOfNotNull(
                    resources.getString(R.string.today_list_moved, names, room),
                    resources.getString(R.string.problems_app_save_failed).takeIf { moved.stopped },
                ).joinToString(" "),
                error = moved.stopped,
                // Plants from an earlier move still wait for their answer, as on the web
                cameIn = (waiting + moved.cameIn).distinct(), entry = entry, receipts = receipts + moved.receipts,
            )
        }
    }

    override fun undoMove() {
        val receipts = state.receipts
        if (receipts.isEmpty()) return
        val entry = state.entry
        start {
            val back = session(app.records.open()).undo(receipts)
            val names = resources.getQuantityString(R.plurals.today_plants, back, back)
            SeasonMoveState(
                message = if (back > 0) resources.getString(R.string.today_list_moved_back, names) else null,
                entry = entry,
            )
        }
    }

    override fun inspect(quarantine: Boolean) {
        val ids = state.cameIn
        if (ids.isEmpty()) return
        val entry = state.entry
        start {
            val count = session(app.records.open()).inspect(ids, quarantine)
            val names = resources.getQuantityString(R.plurals.today_plants, count, count)
            SeasonMoveState(
                message = resources.getString(
                    if (quarantine) R.string.today_list_put_in_quarantine_done else R.string.today_list_checked_for_pests,
                    names,
                ),
                entry = entry,
            )
        }
    }

    override fun dropCameIn() { state = state.copy(cameIn = emptyList(), message = null) }

    override fun trend(problemId: String, trend: UpdateTrend) {
        val entry = state.entry
        start {
            val saved = ProblemTrendSession(
                app.records.open(), owner, app.todayClock, TimeZone.currentSystemDefault(),
                resources.getString(R.string.today_language),
                { app.sync.state.value.active == owner }, { app.sync.localWrite(owner) },
            ).rate(problemId, trend)
            SeasonMoveState(
                message = if (saved) null else resources.getString(R.string.problems_problem_gone),
                error = !saved, messageWhere = MoveMessageWhere.Trend, entry = entry,
            )
        }
    }
}
