package app.stikling.today

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import app.stikling.StiklingApplication
import app.stikling.core.media.MediaStore
import app.stikling.core.model.Subject
import app.stikling.core.photos.covers
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import kotlinx.datetime.TimeZone

/** Where the photos on Today's rows are read from. Without it the rows keep their drawings. */
internal data class RowPhotos(val media: MediaStore, val space: RecordSpace)

internal val LocalRowPhotos = staticCompositionLocalOf<RowPhotos?> { null }

/** The app's own photos in [space]. */
@Composable
internal fun rowPhotos(space: RecordSpace?): RowPhotos? {
    val media = (LocalContext.current.applicationContext as StiklingApplication).media
    return space?.let { RowPhotos(media, it) }
}

/** Gives each row about a plant or cutting its cover photo. Only the ones on the page are looked up. */
internal suspend fun TodayUi.Ready.withPhotos(
    store: RecordStore, space: RecordSpace, subjects: List<Subject>, zone: TimeZone,
): TodayUi.Ready {
    val sections = todo + listOfNotNull(worthALook)
    val shown = sections.flatMap { it.rows + it.coming } + back?.rows.orEmpty()
    val wanted = shown.mapNotNull { it.subjectId }.toSet()
    if (wanted.isEmpty()) return this
    val covers = store.covers(space, subjects.filter { it.id in wanted }, zone) {
        Log.w("Stikling", "Today's photos could not be read", it)
    }
    fun List<RowUi>.covered() = map { row -> row.copy(photoId = row.subjectId?.let(covers::get)) }
    fun SectionUi.covered() = copy(rows = rows.covered(), coming = coming.covered())
    return copy(
        todo = todo.map { it.covered() },
        worthALook = worthALook?.covered(),
        back = back?.let { it.copy(rows = it.rows.covered()) },
    )
}
