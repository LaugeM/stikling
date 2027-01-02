package app.stikling.today

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.today.BoardAction
import app.stikling.core.today.SkipKind
import app.stikling.core.today.TodayButtonTargets
import app.stikling.core.today.UpdateTrend
import app.stikling.rooms.RoomPicker

/**
 * The controls of the plants to bring in before the frost: a room to move them to, Move all in, Undo and
 * Not this year, and Quarantine or Checked for the plants that came in from outside. This is the web's
 * BringIn component.
 */
@Composable
internal fun BringInControls(rows: List<RowUi>, section: String) {
    val moves = LocalTodayMoves.current ?: return
    if (!moves.owner.canEdit) return
    val board = LocalButtonBoard.current ?: return
    val state = moves.state
    val rooms = board.bringInRooms
    // A room can be typed in the picker, so it also stands when none is there yet, as on the web
    RoomPicker(state.entry, rooms, R.string.today_bring_in_room, moves::pick)
    SeasonMessage(state, MoveMessageWhere.BringIn)
    if (state.undoMessage != null && state.undoMessage != state.message) {
        Text(state.undoMessage, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
    }
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (rows.isNotEmpty()) {
            OutlineButton(
                stringResource(R.string.today_move_all_in),
                { moves.move(rows.map { BringInPlant(it.key, it.placeId) }) },
                Modifier.heightIn(min = 48.dp),
                enabled = !state.busy,
            )
        }
        if (state.receipts.isNotEmpty()) {
            OutlineButton(
                stringResource(R.string.map_undo),
                { moves.undoMove() },
                Modifier.heightIn(min = 48.dp),
                enabled = !state.busy,
            )
        }
        SeasonNotThisYear(section)
    }
    CameInControls(state)
}

/** "Moved in" beside one plant: one tap moves it to the room picked under the heading. */
@Composable
internal fun MovedInButton(row: RowUi) {
    val moves = LocalTodayMoves.current ?: return
    if (!moves.owner.canEdit) return
    val label = stringResource(R.string.today_moved_in)
    TextButton(
        onClick = { moves.move(listOf(BringInPlant(row.key, row.placeId))) },
        enabled = !moves.state.busy,
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "${row.name}: $label" },
    ) { Text(label) }
}

/** Quarantine, Checked, no signs, or Not now for the plants that just came in from outside. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CameInControls(state: SeasonMoveState) {
    val moves = LocalTodayMoves.current ?: return
    if (state.cameIn.isEmpty()) return
    val count = state.cameIn.size
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(
            stringResource(R.string.today_list_came_in, pluralStringResource(R.plurals.today_plants, count, count)),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlineButton(stringResource(R.string.list_quarantine), { moves.inspect(true) }, Modifier.heightIn(min = 48.dp), enabled = !state.busy)
            OutlineButton(stringResource(R.string.map_seen_no_signs), { moves.inspect(false) }, Modifier.heightIn(min = 48.dp), enabled = !state.busy)
            TextButton({ moves.dropCameIn() }, enabled = !state.busy) { Text(stringResource(R.string.map_not_now)) }
        }
    }
}

/** Not this year, or Not this winter, for the whole season list: one put-off for every plant in it. */
@Composable
internal fun SeasonNotThisYear(section: String) {
    val actions = LocalTodayButtons.current ?: return
    if (!actions.owner.canEdit) return
    val board = LocalButtonBoard.current ?: return
    val item = "$section:${TodayButtonTargets.SeasonRow}"
    val target = board.targets.later[item] ?: return
    val skip = target.skip ?: return
    val label = stringResource(when (skip.kind) {
        SkipKind.Winter -> R.string.today_not_this_winter
        else -> R.string.td_button_today_not_this_year
    })
    val name = stringResource(when (section) {
        "bringIn" -> R.string.today_bring_in
        "putOut" -> R.string.today_put_out
        else -> R.string.today_winter_light_name
    })
    TextButton(
        onClick = { actions.perform(board.targets.day, BoardAction.Delay(item, target, null), name) },
        enabled = !actions.busy,
        modifier = Modifier.heightIn(min = 48.dp),
    ) { Text(label) }
}

/** How a problem looks, on the row of Today that asks for a look again. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TrendButtons(row: RowUi) {
    val moves = LocalTodayMoves.current ?: return
    if (!moves.owner.canEdit) return
    // The row is on Today because its problem asked to look again today, and that is what an answer is for
    val due = row.lookAgainOn ?: return
    val about = stringResource(R.string.today_how_does_it_look, row.name)
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 4.dp).semantics { contentDescription = about },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (trend in UpdateTrend.entries) {
            val label = stringResource(
                when (trend) {
                    UpdateTrend.Better -> R.string.problems_trend_better
                    UpdateTrend.Same -> R.string.today_trend_same
                    UpdateTrend.Worse -> R.string.problems_trend_worse
                },
            )
            OutlineButton(label, { moves.trend(row.key, due, trend) }, Modifier.heightIn(min = 48.dp), enabled = !moves.state.busy)
        }
    }
}

/** The line a move or an answer wrote, read out when it appears, under the section it belongs to. */
@Composable
internal fun SeasonMessage(state: SeasonMoveState, where: MoveMessageWhere) {
    if (state.messageWhere != where) return
    val text = state.message ?: return
    Text(
        text,
        Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = if (state.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    )
}
