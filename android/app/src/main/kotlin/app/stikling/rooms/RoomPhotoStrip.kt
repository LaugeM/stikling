package app.stikling.rooms

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.plants.PlantPicture
import app.stikling.core.shelves.SHELF_PHOTO_STRIP
import app.stikling.core.shelves.ShelfPicture
import app.stikling.core.storage.RecordSpace
import app.stikling.photos.AddPhotoButton
import app.stikling.photos.PhotoTarget
import app.stikling.plants.LocalPhoto
import kotlinx.datetime.LocalDate

/** A shelf photo as a square thumbnail, at least 48 dp each way, opening the photo when the page can open pages. */
@Composable
private fun RoomPhotoTile(photo: ShelfPicture, space: RecordSpace, label: String, revision: Long, open: (() -> Unit)?) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    Box(
        Modifier.size(112.dp).clip(MaterialTheme.shapes.medium)
            .then(if (open == null) Modifier else Modifier.clickable(role = Role.Button, onClick = open))
            .semantics { contentDescription = label },
    ) {
        LocalPhoto(
            app.media, space, PlantPicture(photo.id, photo.takenAt, null), label,
            Modifier.size(112.dp), large = false, inRow = true, revision = revision,
        )
    }
}

/**
 * The shelf photos of a room or spot as on the web's RoomPage: the first six in a strip, and All photos once there are
 * more than six. Tapping one opens it. Nothing is drawn when the place has none.
 */
@Composable
internal fun RoomPhotoStrip(
    photos: List<ShelfPicture>,
    space: RecordSpace,
    date: (LocalDate) -> String,
    revision: Long,
    onOpenPhoto: ((String) -> Unit)?,
    onAllPhotos: (() -> Unit)?,
) {
    if (photos.isEmpty()) return
    LazyRow(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(photos.take(SHELF_PHOTO_STRIP), key = { it.id }) { photo ->
            RoomPhotoTile(photo, space, stringResource(R.string.shelf_photos_tile_label, date(photo.day)),
                revision, onOpenPhoto?.let { open -> { open(photo.id) } })
        }
    }
    if (photos.size > SHELF_PHOTO_STRIP && onAllPhotos != null) {
        LinkButton(stringResource(R.string.room_photos_all), onAllPhotos, Modifier.heightIn(min = 48.dp))
    }
}

/**
 * The camera and gallery button of one room or spot. A photo taken or chosen here goes straight onto the place, as on
 * the web's add-photo sheet, and what went wrong is read out under the button. Only an editor sees it.
 */
@Composable
internal fun RoomPhotoAddButton(space: RecordSpace, placeId: String, enabled: Boolean = true) {
    val activity = LocalActivity.current as? MainActivity ?: return
    val app = activity.application as StiklingApplication
    val state by app.photos.state.collectAsStateWithLifecycle()
    val target = PhotoTarget(space, SubjectType.Place, placeId)
    Column {
        AddPhotoButton(
            busy = target in state.busy,
            result = state.button?.takeIf { it.target == target },
            onTake = { activity.photoLaunchers.takePhoto(target) },
            onChoose = { activity.photoLaunchers.chooseFromGallery(target) },
            enabled = enabled,
            missing = state.missingFor(target),
            onMissingSeen = app.photos::missingSeen,
        )
    }
}
