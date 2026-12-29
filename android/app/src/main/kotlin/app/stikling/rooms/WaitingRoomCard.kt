package app.stikling.rooms

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import app.stikling.moving.Words

/** Rooms still shows the waiting count to a reader. Only an editor gets the placement action. */
@Composable
internal fun WaitingRoomButton(count: Int, open: (() -> Unit)?) {
    val resources = LocalResources.current
    val words = remember(resources) { Words(resources) }
    val title = words.count("Moving.StillToPlace", count)
    if (open == null) Text(title)
    else ActionRow(title, words.get("Moving.StillToPlaceDetail"), open)
}
