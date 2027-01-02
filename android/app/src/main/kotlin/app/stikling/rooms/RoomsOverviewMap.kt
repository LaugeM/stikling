package app.stikling.rooms

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.constrainHeight
import app.stikling.R
import app.stikling.core.maps.MapView
import app.stikling.core.maps.homeTiles
import app.stikling.core.rooms.MapBook
import app.stikling.core.rooms.RoomMapReader
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.maps.MapDrawing
import app.stikling.maps.MapDrawingHeight
import app.stikling.problems.Chips
import app.stikling.problems.SecondaryButton
import app.stikling.readings.RoomTextButton
import app.stikling.readings.live
import java.util.concurrent.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** The drawing on Rooms opens the room's page, not its map. Its list still works if the drawing cannot be read. */
@Composable
internal fun RoomsOverviewMap(space: RecordSpace, revision: Long, language: String, openStore: suspend () -> RecordStore,
                              openRoom: (String) -> Unit) {
    var book by remember(space, language) { mutableStateOf<MapBook?>(null) }
    var failed by remember(space, language) { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var flat by rememberSaveable(space.id) { mutableStateOf(false) }
    var turn by rememberSaveable(space.id) { mutableIntStateOf(0) }
    LaunchedEffect(space, revision, language, attempt) {
        try {
            book = withContext(Dispatchers.Default) {
                val store = openStore()
                store.withPullLock { RoomMapReader(store,space,TimeZone.currentSystemDefault()).load(language) }
            }
            failed = false
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { book = null; failed = true }
    }
    val map = book
    val rooms = remember(map) { map?.home().orEmpty() }
    // The map sits above tappable room rows. Reserve the actual canvas AND its naturally measured
    // controls until it loads, including on failure/retry; a late read must never move a tap target.
    Column {
        DrawingSlot(showFailure = failed || (map != null && rooms.isEmpty()), onRetry = { attempt++ }) {
            if (map != null && rooms.isNotEmpty()) {
                val tiles = remember(map, rooms) { homeTiles(map, rooms) }
                MapDrawing(rooms.maxOf { it.box.x + it.box.width }, rooms.maxOf { it.box.y + it.box.depth }, .5, tiles,
                    if (flat) MapView.Flat else MapView.Angled, turn, null, stringResource(R.string.map_home_row_detail)) {
                    openRoom(it.place)
                }
            } else {
                Box(Modifier.fillMaxWidth().height(MapDrawingHeight), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
        }
        Chips(listOf(false to stringResource(R.string.map_view3_d), true to stringResource(R.string.map_view_flat)),
            { it == flat }, { flat = it }, enabled = rooms.isNotEmpty())
        SecondaryButton(stringResource(R.string.map_turn), rooms.isNotEmpty(), { turn = (turn + 1) % 4 })
    }
}

/** Reserve space for both the canvas and the whole retry panel, even with large text in a narrow window. */
@Composable
private fun DrawingSlot(showFailure: Boolean, onRetry: () -> Unit, drawing: @Composable () -> Unit) {
    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val childConstraints = constraints.copy(minHeight = 0)
        // Measure with the real typography and wrapping. The unplaced panel is neither an action nor a live message.
        val failure = subcompose("failure") {
            Column(if (showFailure) Modifier else Modifier.clearAndSetSemantics {}) {
                Text(stringResource(R.string.rooms_failed), if (showFailure) Modifier.live() else Modifier)
                RoomTextButton(onClick = onRetry, enabled = showFailure) {
                    Text(stringResource(R.string.rooms_try_again))
                }
            }
        }.single().measure(childConstraints)
        val height = constraints.constrainHeight(maxOf(MapDrawingHeight.roundToPx(), failure.height))
        val visible = if (showFailure) failure else subcompose("drawing", drawing).single()
            .measure(childConstraints.copy(maxHeight = height))
        layout(constraints.maxWidth, height) {
            visible.placeRelative(0, (height - visible.height) / 2)
        }
    }
}
