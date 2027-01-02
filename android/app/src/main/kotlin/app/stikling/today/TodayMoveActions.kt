package app.stikling.today

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.rooms.FrostExposedDestination
import app.stikling.core.rooms.RoomMoveReceipt
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.UpdateTrend
import app.stikling.rooms.PlaceEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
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
    /** Keep the move visible if a trend or a failed save needs its own message. */
    val undoMessage: String? = null,
) {
    /** Whether the list has something to say even when no plant is left to bring in. */
    val keepsBringIn get() = receipts.isNotEmpty() || cameIn.isNotEmpty() ||
        (message != null && messageWhere == MoveMessageWhere.BringIn)
}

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
    /** Moves [plants] to the room picked for the list: one plant, or the whole list. */
    fun move(plants: List<BringInPlant>)
    fun undoMove()
    /** Quarantine, or a check for pests, on the plants that came in. */
    fun inspect(quarantine: Boolean)
    fun dropCameIn()
    /** How the problem looks, added to its history as its page's form does, answering its look again [due]. */
    fun trend(problemId: String, due: LocalDate, trend: UpdateTrend)
}

internal val LocalTodayMoves = compositionLocalOf<TodayMoveActions?> { null }

/** The key a collection's moves live under, with the sign-in and the role, so none of them is shared. */
internal fun todayMovesKey(active: ActiveRecords) =
    "today-moves-${active.space.id}-${System.identityHashCode(active.login)}-${active.role}"

@Composable
internal fun rememberTodayMoves(app: StiklingApplication, active: ActiveRecords?, reload: () -> Unit): TodayMoveActions? {
    if (active == null) return null
    val onReload by rememberUpdatedState(reload)
    val model: TodayMoveActionsModel = viewModel(key = todayMovesKey(active)) { TodayMoveActionsModel(app, active) }
    // The screen can be made again while the model stays, so the refresh it asks for is the one on screen now
    SideEffect { model.reload = { onReload() } }
    return model
}

/**
 * Holds the moves of the plants to bring in and the answers on Look again rows through a turn of the phone, one
 * per open collection, so a move that was saved keeps its Undo and the plants still waiting for an answer.
 */
internal class TodayMoveActionsModel(
    private val app: StiklingApplication, override val owner: ActiveRecords,
    private val current: () -> ActiveRecords? = { app.sync.state.value.active },
    private val openStore: suspend () -> RecordStore = { app.records.open() },
) : ViewModel(), TodayMoveActions {
    override var state by mutableStateOf(SeasonMoveState())
        private set

    /** Asks Today to read the collection again after a write. Set by the screen that shows it. */
    var reload: () -> Unit = {}

    override fun pick(entry: PlaceEntry) { state = state.copy(entry = entry) }

    override fun dismiss() { state = state.copy(message = null, error = false, receipts = emptyList(), undoMessage = null) }

    private fun isCurrent() = current() == owner

    private fun session(store: RecordStore) = BringInSession(
        store, owner, app.getString(R.string.today_language), app.todayClock, TimeZone.currentSystemDefault(),
        ::isCurrent, { app.sync.localWrite(owner) },
    )

    /** Runs one write off the main thread. The state as it was when the tap landed is where the answer goes. */
    private fun start(build: suspend () -> SeasonMoveState) {
        if (state.busy || !isCurrent()) return
        val before = state
        state = before.copy(busy = true, message = null, error = false)
        viewModelScope.launch {
            val next = try {
                withContext(Dispatchers.IO) { build() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A refused move took nothing back, so the Undo of the last batch stays as it was.
                if (e is FrostExposedDestination) before.copy(
                    message = app.getString(R.string.today_bring_in_frost), error = true,
                    messageWhere = MoveMessageWhere.BringIn,
                ) else before.copy(
                    message = app.getString(R.string.problems_app_save_failed), error = true,
                    messageWhere = MoveMessageWhere.BringIn,
                )
            }
            // Kept also when another collection was opened meanwhile, so this one has its Undo when it is back
            state = next
            if (isCurrent()) reload()
        }
    }

    override fun move(plants: List<BringInPlant>) {
        if (plants.isEmpty() || state.busy || !isCurrent()) return
        val previous = state
        val entry = state.entry
        val waiting = state.cameIn
        val room = entry.place?.trim()
        if (room.isNullOrEmpty()) {
            state = state.copy(message = app.getString(R.string.today_bring_in_pick), error = false,
                messageWhere = MoveMessageWhere.BringIn)
            return
        }
        start {
            // A second tap before Today reloads says nothing about the plants that stand where the last batch put them
            val moved = session(openStore()).move(plants, room, previous.receipts.associate { it.id to it.to })
            val elsewhere = app.resources.getQuantityString(R.plurals.today_list_elsewhere, moved.elsewhere, moved.elsewhere)
            if (moved.moved == 0) {
                if (moved.elsewhere == 0) return@start previous
                return@start previous.copy(message = elsewhere, error = false, messageWhere = MoveMessageWhere.BringIn)
            }
            val names = app.resources.getQuantityString(R.plurals.today_plants, moved.moved, moved.moved)
            val summary = app.getString(R.string.today_list_moved, names, room)
            val warning = listOfNotNull(
                elsewhere.takeIf { moved.elsewhere > 0 },
                app.getString(R.string.problems_app_save_failed).takeIf { moved.stopped },
            ).joinToString(" ")
            SeasonMoveState(
                message = warning.ifEmpty { summary }, undoMessage = summary,
                error = moved.stopped,
                // Plants from an earlier move still wait for their answer, as on the web
                cameIn = (waiting + moved.cameIn).distinct(), entry = entry, receipts = moved.receipts,
            )
        }
    }

    override fun undoMove() {
        val receipts = state.receipts
        if (receipts.isEmpty()) return
        val before = state
        start {
            val back = session(openStore()).undo(receipts)
            if (back == 0) return@start before.copy(
                message = app.getString(R.string.today_undo_changed), error = true,
                messageWhere = MoveMessageWhere.BringIn, receipts = emptyList(), undoMessage = null,
            )
            val names = app.resources.getQuantityString(R.plurals.today_plants, back, back)
            SeasonMoveState(
                message = app.getString(R.string.today_list_moved_back, names),
                cameIn = before.cameIn - receipts.map { it.id }.toSet(),
                entry = before.entry,
            )
        }
    }

    override fun inspect(quarantine: Boolean) {
        val ids = state.cameIn
        if (ids.isEmpty()) return
        val entry = state.entry
        start {
            val count = session(openStore()).inspect(ids, quarantine)
            val names = app.resources.getQuantityString(R.plurals.today_plants, count, count)
            SeasonMoveState(
                message = app.getString(
                    if (quarantine) R.string.today_list_put_in_quarantine_done else R.string.today_list_checked_for_pests,
                    names,
                ),
                entry = entry,
            )
        }
    }

    override fun dropCameIn() {
        state = state.copy(cameIn = emptyList(), message = state.message.takeIf { state.receipts.isNotEmpty() })
    }

    override fun trend(problemId: String, due: LocalDate, trend: UpdateTrend) {
        if (state.busy || !isCurrent()) return
        state = state.copy(busy = true, message = null, error = false)
        viewModelScope.launch {
            val answered = try {
                withContext(Dispatchers.IO) {
                    ProblemTrendSession(
                        openStore(), owner, app.todayClock, TimeZone.currentSystemDefault(),
                        app.getString(R.string.today_language),
                        ::isCurrent, { app.sync.localWrite(owner) },
                    ).rate(problemId, trend, due)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            // Only what the answer says changes: Undo and the plants still waiting are kept
            state = state.copy(
                busy = false,
                message = when (answered) {
                    true -> null
                    false -> app.getString(R.string.today_look_again_changed)
                    null -> app.getString(R.string.problems_app_save_failed)
                },
                error = answered != true,
                messageWhere = MoveMessageWhere.Trend,
            )
            if (isCurrent()) reload()
        }
    }
}
