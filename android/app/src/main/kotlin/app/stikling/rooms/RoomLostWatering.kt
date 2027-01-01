package app.stikling.rooms

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import app.stikling.StiklingApplication
import app.stikling.core.rooms.RoomPageView
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.TodayLoader
import app.stikling.edits.sheetOwner
import app.stikling.today.LostForm
import app.stikling.today.LostScopeUi
import app.stikling.today.LocalTodayButtons
import app.stikling.today.lostScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * The lost-watering choice from the dots on the page of a room or a spot, for that place alone. It is the
 * same form as on Today, with the place already chosen, and it saves through the same actions. Back or a
 * tap beside the sheet returns to the page, Cancel to its menu.
 */
@Composable
internal fun RoomLostWatering(
    view: RoomPageView,
    space: RecordSpace,
    person: RecordSpace,
    openStore: suspend () -> RecordStore,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    val actions = LocalTodayButtons.current ?: return
    PlaceSheet(view.name, onDismiss = onDismiss) {
        if (!actions.owner.canEdit) return@PlaceSheet
        val app = LocalContext.current.applicationContext as StiklingApplication
        val resources = LocalResources.current
        val zone = TimeZone.currentSystemDefault()
        val today = app.todayClock.now().toLocalDateTime(zone).date
        var scope by remember(view.place.id) { mutableStateOf<LostScopeUi?>(null) }
        // A save refused because the watering had changed reloads this, so the choice starts over from what is stored now.
        val notice = actions.notice
        LaunchedEffect(view.place.id, notice) {
            scope = withContext(Dispatchers.Default) {
                lostScope(TodayLoader(openStore(), person).load(space, today, zone), resources)
            }
        }
        val lost = scope
        if (lost == null) {
            CircularProgressIndicator(Modifier.padding(top = 16.dp))
            return@PlaceSheet
        }
        key(actions.owner.sheetOwner, today.toString()) {
            LostForm(lost, today, actions, fixed = view.place.id, close = onCancel)
        }
    }
}
