package app.stikling.rooms

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.maps.MapView
import app.stikling.core.maps.homeTiles
import app.stikling.core.rooms.MapBook
import app.stikling.core.rooms.RoomMapReader
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.maps.MapDrawing
import app.stikling.problems.Chips
import app.stikling.problems.SecondaryButton
import java.util.concurrent.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** The drawing on Rooms opens the room's page, not its map. Its list still works if the drawing cannot be read. */
@Composable
internal fun RoomsOverviewMap(space: RecordSpace, revision: Long, language: String, openStore: suspend () -> RecordStore,
                              openRoom: (String) -> Unit) {
    var book by remember(space, language) { mutableStateOf<MapBook?>(null) }
    var failed by remember(space) { mutableStateOf(false) }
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
    if (failed) {
        app.stikling.readings.RetryRoom { attempt++ }
        return
    }
    val map = book ?: return
    val rooms = remember(map) { map.home() }
    if (rooms.isEmpty()) return
    val tiles = remember(map, rooms) { homeTiles(map, rooms) }
    Column {
        MapDrawing(rooms.maxOf { it.box.x+it.box.width },rooms.maxOf { it.box.y+it.box.depth },.5,tiles,
            if (flat) MapView.Flat else MapView.Angled,turn,null,stringResource(R.string.map_home_row_detail)) { hit -> openRoom(hit.place) }
        Chips(listOf(false to stringResource(R.string.map_view3_d), true to stringResource(R.string.map_view_flat)),
            { it == flat }, { flat = it })
        SecondaryButton(stringResource(R.string.map_turn), true, { turn = (turn+1)%4 })
    }
}
