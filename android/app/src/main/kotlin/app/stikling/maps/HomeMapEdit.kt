package app.stikling.maps

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.core.maps.*
import app.stikling.core.rooms.*
import app.stikling.problems.Buttons
import app.stikling.problems.Heading
import app.stikling.problems.Chips
import app.stikling.problems.Label
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title

@Composable
internal fun HomeMapEdit(active: ActiveRecords, back: () -> Unit, open: (MapLink) -> Unit) =
    OpenMaps(active, "arrange-home", 0, true, back, stringResource(R.string.map_home_title)) { s, book ->
        HomeArrangeView(s, book, back, open)
    }

@Composable
internal fun HomeArrangeView(s: MapsSession, book: MapBook, back: () -> Unit, open: (MapLink) -> Unit) {
    if (book.rooms.none { !it.left }) {
        MapPage {
            MapBack(stringResource(R.string.map_home_title), go = back)
            Title(stringResource(R.string.map_home_edit_title))
            Panel {
                Muted(stringResource(R.string.map_home_no_rooms))
                if (canAddMapRoom(s.active)) PrimaryButton(stringResource(R.string.map_home_add_rooms), true, {
                    open(MapLink.Place(null))
                })
            }
        }
        return
    }
    MapEditor(s, book, null, back, { open(MapLink.Arrange(it)) }) { form, enabled, edit, ask ->
        val visible = remember(book) { book.rooms.filterNot { it.left }.map { it.id }.toSet() }
        val home = remember(book, form) { book.home(form.positions(visible)) }
        var picked by rememberSaveable { mutableStateOf(home.first().at.id) }
        val at = home.find { it.at.id == picked }?.at ?: home.first().at
        val room = book.place(at.id)!!
        Title(stringResource(R.string.map_home_edit_title))
        Muted(stringResource(R.string.map_home_edit_hint))
        MapDrawing(home.maxOf { it.box.x + it.box.width }, home.maxOf { it.box.y + it.box.depth }, .5,
            homeTiles(book, home), DrawingView.Angled, 0, at.id, stringResource(R.string.map_home_room_to_move)) { id ->
            if (enabled) picked = book.items.find { it.id == id }?.let { book.room(it.at)?.id } ?: id
        }
        Panel {
            Label(stringResource(R.string.map_home_room_to_move))
            Chips(home.map { it.at.id to book.place(it.at.id)!!.name }, { it == at.id }, { picked = it }, enabled)
        }
        Panel {
            Heading(room.name)
            Notice(stringResource(R.string.map_home_where, at.row + 1, home.distinctBy { it.at.row }.size,
                at.column + 1, home.count { it.at.row == at.row }))
            Buttons {
                for ((move, label) in listOf(
                    RoomMove.Left to R.string.map_nudge_left, RoomMove.Right to R.string.map_nudge_right,
                    RoomMove.Back to R.string.map_nudge_farther, RoomMove.Closer to R.string.map_nudge_closer,
                    RoomMove.Turn to R.string.map_turn,
                )) {
                    val next = form.move(at.id, move, visible)
                    Action(stringResource(label), enabled && next != form) { edit(next) }
                }
            }
            // Immediately follows the wrapping controls, not five full button rows away.
            Notice(stringResource(R.string.map_home_step, at.turn * 90))
            Action(stringResource(R.string.map_home_change_size, room.name), enabled) {
                ask(room.id)
            }
        }
    }
}
