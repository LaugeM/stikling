package app.stikling.rooms

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.rooms.Room
import kotlinx.serialization.Serializable

/** What a room picker holds: "Kitchen / Window", as on the web, and what is being typed for a new room or spot. */
@Serializable
internal data class PlaceEntry(val place: String? = null, val typingRoom: Boolean = false, val typingSpot: Boolean = false, val draft: String = "")

/** The rooms as chips, then the spots in the one picked, with a box for one that isn't there yet. */
@Composable
internal fun RoomPicker(entry: PlaceEntry, rooms: List<Room>, label: Int, change: (PlaceEntry) -> Unit) {
    val place = entry.place?.trim().orEmpty()
    val room = place.substringBefore(" / ").trim().ifEmpty { null }
    val spot = if (" / " in place) place.substringAfter(" / ").trim().ifEmpty { null } else null
    fun same(a: String?, b: String?) = a?.trim().equals(b?.trim(), ignoreCase = true)
    fun combine(room: String?, spot: String?) =
        room?.takeIf { it.isNotBlank() }?.let { if (spot.isNullOrBlank()) it else "$it / $spot" }

    Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PickChip(stringResource(R.string.act_potup_no_room), entry.place == null && !entry.typingRoom, { change(PlaceEntry()) })
        // A room that was picked already stays on offer, even when it isn't one of the rooms any more
        val names = rooms.map { it.name } +
            listOfNotNull(room.takeIf { !entry.typingRoom && rooms.none { known -> same(known.name, it) } })
        for (name in names) PickChip(name, !entry.typingRoom && same(name, room), { change(PlaceEntry(name)) })
        PickChip(stringResource(R.string.act_potup_new_room), entry.typingRoom, { change(PlaceEntry(typingRoom = true)) })
    }
    if (entry.typingRoom) {
        OutlinedTextField(
            entry.draft, { change(entry.copy(draft = it, place = it.trim().ifEmpty { null })) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(stringResource(R.string.act_potup_new_room_label)) },
            placeholder = { Text(stringResource(R.string.act_potup_room_example)) },
        )
    }
    if (room != null) {
        Text(stringResource(R.string.act_potup_spot_in, room), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PickChip(stringResource(R.string.act_potup_anywhere, room), spot == null && !entry.typingSpot, { change(PlaceEntry(room)) })
            val known = rooms.find { same(it.name, room) }?.spots?.map { it.name }.orEmpty()
            val spots = known + listOfNotNull(spot.takeIf { !entry.typingSpot && known.none { other -> same(other, it) } })
            for (name in spots) PickChip(name, !entry.typingSpot && same(name, spot), { change(PlaceEntry(combine(room, name))) })
            PickChip(stringResource(R.string.act_potup_new_spot), entry.typingSpot, { change(PlaceEntry(room, typingSpot = true)) })
        }
        if (entry.typingSpot) {
            OutlinedTextField(
                entry.draft, { change(entry.copy(draft = it, place = combine(room, it.trim()))) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.act_potup_new_spot_label, room)) },
                placeholder = { Text(stringResource(R.string.act_potup_spot_example)) },
            )
        }
    }
    Text(stringResource(R.string.act_potup_spot_hint), style = MaterialTheme.typography.bodyMedium)
}
