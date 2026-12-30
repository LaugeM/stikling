package app.stikling.today

import android.util.Log
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.stikling.StiklingApplication
import app.stikling.core.media.MediaStore
import app.stikling.core.model.Subject
import app.stikling.core.photos.coverPictures
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.plants.LocalPhoto
import kotlinx.datetime.TimeZone

/**
 * Where the photos on Today's rows are read from. Without it the rows keep their drawings. A new [revision], as after
 * a sync, reads them again, since a photo may have arrived.
 */
internal data class RowPhotos(val media: MediaStore, val space: RecordSpace, val revision: Long)

internal val LocalRowPhotos = compositionLocalOf<RowPhotos?> { null }

/** The app's own photos in [space]. */
@Composable
internal fun rowPhotos(space: RecordSpace?, revision: Long): RowPhotos? {
    val media = (LocalContext.current.applicationContext as StiklingApplication).media
    return space?.let { RowPhotos(media, it, revision) }
}

/** The row's cover photo, or [drawing] when it has none and while the photo is being read. */
@Composable
internal fun PhotoOr(
    row: RowUi, least: Modifier, over: (@Composable BoxScope.() -> Unit)? = null, drawing: @Composable () -> Unit,
) {
    val photos = LocalRowPhotos.current
    val photoId = row.photoId
    if (photoId == null || photos == null) {
        drawing()
        return
    }
    LocalPhoto(
        photos.media, photos.space, PlantPicture(photoId, null, null, row.photoCrop), row.name, least,
        shape = RoundedCornerShape(10.dp), inRow = true, revision = photos.revision, instead = drawing, over = over,
    )
}

/** Gives each row about a plant or cutting its cover photo. Only the ones on the page are looked up. */
internal suspend fun TodayUi.Ready.withPhotos(
    store: RecordStore, space: RecordSpace, subjects: List<Subject>, zone: TimeZone,
): TodayUi.Ready {
    val sections = todo + listOfNotNull(worthALook)
    val groups = sections.flatMap { it.care + it.careComing }
    val shown = sections.flatMap { it.rows + it.coming } + groups.flatMap { it.rows } + back?.rows.orEmpty()
    val wanted = shown.mapNotNull { it.subjectId }.toSet()
    if (wanted.isEmpty()) return this
    val covers = store.coverPictures(space, subjects.filter { it.id in wanted }, zone) {
        Log.w("Stikling", "Today's photos could not be read", it)
    }
    fun RowUi.covered(): RowUi {
        val picture = subjectId?.let(covers::get)
        return copy(photoId = picture?.id, photoCrop = picture?.crop)
    }
    fun List<RowUi>.covered() = map { it.covered() }
    // A care card builds its rows again from its items after something is marked done, so both get the photo
    fun CareGroupUi.covered() = copy(rows = rows.covered(), items = items.map { it.copy(row = it.row.covered()) })
    fun SectionUi.covered() = copy(
        rows = rows.covered(), coming = coming.covered(),
        care = care.map { it.covered() }, careComing = careComing.map { it.covered() },
    )
    return copy(
        todo = todo.map { it.covered() },
        worthALook = worthALook?.covered(),
        back = back?.let { it.copy(rows = it.rows.covered()) },
    )
}
