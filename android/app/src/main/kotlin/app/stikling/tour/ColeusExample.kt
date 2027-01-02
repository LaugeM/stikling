package app.stikling.tour

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.scale
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.tour.*
import app.stikling.photos.PhotoConverter
import app.stikling.storage.RestoreCleanupException
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

private fun Resources.exampleWords(): ExampleWords {
    val mother = getString(R.string.tour_mother_nickname)
    return ExampleWords(mother, getString(R.string.tour_young_nickname), getString(R.string.tour_first_cutting_nickname),
        getString(R.string.tour_current_cutting_nickname), getString(R.string.tour_tag), getString(R.string.tour_container),
        getString(R.string.tour_mother_notes), getString(R.string.tour_young_notes, mother), getString(R.string.tour_current_cutting_notes),
        getString(R.string.tour_mother_note), getString(R.string.tour_young_note), getString(R.string.tour_day_one_note),
        getString(R.string.tour_first_root_note), getString(R.string.tour_roots_note))
}

/** The five bundled JPEGs are already sized, with metadata removed, by tools/example-photos. */
private fun Resources.shot(photo: ExamplePhoto): BundledShot {
    val full = assets.open(photo.file).use { it.readBytes() }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(full, 0, full.size, bounds)
    require(bounds.outWidth > 0 && bounds.outHeight > 0)
    val (w, h) = PhotoConverter.fit(bounds.outWidth, bounds.outHeight, 360)
    val options = BitmapFactory.Options().apply {
        inSampleSize = 1
        while (bounds.outWidth / (inSampleSize * 2) >= w && bounds.outHeight / (inSampleSize * 2) >= h) inSampleSize *= 2
    }
    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(full, 0, full.size, options))
    val small = bitmap.scale(w, h)
    val thumb = try {
        ByteArrayOutputStream().use { out -> check(small.compress(Bitmap.CompressFormat.JPEG, 82, out)); out.toByteArray() }
    } finally {
        if (small !== bitmap) small.recycle()
        bitmap.recycle()
    }
    return BundledShot(full, thumb, bounds.outWidth, bounds.outHeight)
}

internal data class OpenedTour(val route: TourRoute, val imagesPending: Boolean = false)

internal suspend fun StiklingApplication.openColeusExample(owner: ActiveRecords) = withContext(Dispatchers.IO) {
    // This existing gate only pauses sync and image fetches; it does not fetch or require a connection.
    var route = TourRoute.Full
    var committed = false
    try {
        sync.commitReceived(owner) {
            route = ExampleTour(records.open(), media, owner.space).start(todayClock.now(), TimeZone.currentSystemDefault(),
                owner.personId, resources.exampleWords(), resources::shot, { check(owner.canEdit && sync.state.value.active == owner) },
                { committed = true; sync.localWrite(owner) })
        }
        OpenedTour(route)
    } catch (e: RestoreCleanupException) {
        // SQLite already has this whole example; do not report an unsaved example or invite a second write.
        if (!committed) throw e
        OpenedTour(TourRoute.Full, imagesPending = true)
    }
}

internal suspend fun StiklingApplication.removeColeusExample(owner: ActiveRecords) = withContext(Dispatchers.IO) {
    var committed = false
    try {
        sync.commitReceived(owner) {
            ExampleTour(records.open(), media, owner.space).remove(todayClock.now(), TimeZone.currentSystemDefault(),
                { check(owner.canEdit && sync.state.value.active == owner) },
                { committed = true; sync.localWrite(owner) })
        }
    } catch (e: RestoreCleanupException) {
        // The receipt will finish removing the files on the next access or restart.
        if (!committed) throw e
    }
}
