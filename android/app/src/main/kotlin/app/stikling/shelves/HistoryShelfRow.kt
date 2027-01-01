package app.stikling.shelves

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.care.SubjectType
import app.stikling.core.photos.Crop
import app.stikling.core.plants.PlantPicture
import app.stikling.core.shelves.HistoryShelfPhoto
import app.stikling.plants.DiaryText
import app.stikling.plants.PagePhotos

/** Both ids come from stored GUIDs. Keeping the type distinguishes a cutting from a plant with the same id. */
internal fun markedShelfRoute(photo: String, kind: SubjectType, owner: String) = "shelfphoto:$photo?${kind.name}=$owner"

@Composable
internal fun HistoryShelfRow(shot: HistoryShelfPhoto, words: DiaryText, photos: PagePhotos,
                             showDay: Boolean, open: (String) -> Unit) {
    val date = words.fullDate(shot.day)
    val label = stringResource(R.string.r15_shelf_history_open, date)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_camera), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.r15_shelf_history_label), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val stamp = listOfNotNull(date.takeIf { showDay }, words.entryTime(shot.at, null)).joinToString(" · ")
        if (stamp.isNotEmpty()) Text(stamp, style = MaterialTheme.typography.bodySmall)
        shot.place?.let { Text(it) }
        Box(Modifier.size(96.dp).clickable(role = Role.Button) { open(shot.id) }
            .semantics { contentDescription = label }) {
            val tile = PlantPicture(shot.id, shot.at, null, Crop.from(shot.point.x, shot.point.y, 2.5))
            // The row reads only local media. It is not in the subject photo viewer, picker or edit menu.
            photos.LocalTile(tile, label, Modifier.matchParentSize().clearAndSetSemantics { })
        }
    }
}
