package app.stikling.maps

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.core.rooms.*
import app.stikling.core.storage.webField
import app.stikling.problems.Body
import app.stikling.problems.Buttons
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import kotlinx.serialization.json.*

@Composable
internal fun HomeMap(active: ActiveRecords, revision: Long, plant: String? = null, cutting: String? = null,
    room: String? = null, back: () -> Unit, open: (MapLink) -> Unit) =
    OpenMaps(active, "home|$room|$plant|$cutting", revision, false, back, stringResource(R.string.map_room_list)) { _, book ->
        HomeView(active, book, plant, cutting, room, back, open)
    }

@Composable
internal fun HomeView(active: ActiveRecords, book: MapBook, plant: String? = null, cutting: String? = null,
    room: String? = null, back: () -> Unit, open: (MapLink) -> Unit) {
    val home = remember(book) { book.home() }
    var turn by rememberSaveable { mutableIntStateOf(0) }
    var flat by rememberSaveable { mutableStateOf(false) }
    var redirected by rememberSaveable { mutableStateOf(false) }
    val subject = book.items.find { it.id == (plant ?: cutting) }
    val found = book.room(subject?.at)?.takeUnless { it.left }
    fun roomLink(id: String) = MapLink.Room(id, subject?.takeIf { found?.id == id }?.id)
    val forward = LocalMapForward.current ?: open
    LaunchedEffect(home.size) {
        if (home.size == 1 && !redirected) {
            redirected = true
            forward(MapLink.Room(home.single().at.id, plant ?: cutting))
        }
    }
    MapPage {
        val parent = subject?.name ?: room?.let { book.place(it) }?.let { stringResource(R.string.map_title, it.name) }
            ?: stringResource(R.string.map_room_list)
        MapBack(parent, go = back)
        Title(stringResource(R.string.map_home_title))
        if (home.isEmpty()) {
            Panel {
                Muted(stringResource(R.string.map_home_no_rooms))
                if (canAddMapRoom(active)) PrimaryButton(stringResource(R.string.map_home_add_rooms), true, {
                    open(MapLink.Place(null))
                })
            }
        } else {
            val arranged = book.rooms.filterNot { it.left }.count { r ->
                (r.stored.webField("homeRow") as? JsonPrimitive)?.intOrNull != null &&
                    (r.stored.webField("homeColumn") as? JsonPrimitive)?.intOrNull != null
            }
            Muted(stringResource(when {
                arranged == 0 -> R.string.map_guess
                arranged < home.size -> R.string.map_home_some_guessed
                else -> R.string.map_home_row_detail
            }))
            MapDrawing(home.maxOf { it.box.x + it.box.width }, home.maxOf { it.box.y + it.box.depth }, .5,
                homeTiles(book, home), if (flat) DrawingView.Flat else DrawingView.Angled, turn,
                subject?.takeIf { found != null }?.id ?: room, stringResource(R.string.map_home_row_detail)) { id ->
                val tapped = book.items.find { it.id == id }
                val owner = book.room(tapped?.at)
                open(if (tapped != null && owner != null) MapLink.Room(owner.id, tapped.id) else roomLink(id))
            }
            Buttons {
                Action(stringResource(if (flat) R.string.map_view3_d else R.string.map_view_flat)) { flat = !flat }
                Action(stringResource(R.string.map_turn)) { turn = (turn + 1) % 4 }
            }
            if (subject != null) Panel {
                if (found != null) {
                    Body(stringResource(R.string.map_home_is_in, subject.name, listOfNotNull(found.name,
                        book.place(subject.at.orEmpty())?.takeIf { it.id != found.id }?.name).joinToString(" / ")))
                    PrimaryButton(stringResource(R.string.map_home_show_in_room), true, { open(roomLink(found.id)) })
                } else Notice(stringResource(R.string.map_home_not_in, subject.name))
            }
            if (active.canEdit) {
                val arrange = stringResource(R.string.map_home_edit_title)
                if (found == null) PrimaryButton(arrange, true, { open(MapLink.ArrangeHome) })
                else Action(arrange) { open(MapLink.ArrangeHome) }
            }
            Heading(stringResource(R.string.map_home_list_heading))
            for (r in home) {
                val place = book.place(r.at.id)!!
                val items = book.items.filter { book.room(it.at)?.id == place.id }
                Panel {
                    Action(place.name) { open(roomLink(place.id)) }
                    Muted(stringResource(R.string.map_spot_counts, items.count { !it.cutting }, items.count { it.cutting }))
                }
            }
        }
    }
}
