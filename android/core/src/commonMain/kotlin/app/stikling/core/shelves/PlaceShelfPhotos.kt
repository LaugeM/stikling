package app.stikling.core.shelves

import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.live
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.today.Places
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone

/** How many shelf photos a room or spot shows in its strip before All photos. */
const val SHELF_PHOTO_STRIP = 6

/** A context that only reads. Nothing here makes a record, so [WriteContext.newId] is never asked. */
private fun reading(space: RecordSpace, zone: TimeZone) =
    WriteContext(space, MIN_INSTANT, zone, null) { error("Reading does not make ids.") }

/**
 * The shelf photos of one place, counting its spots when it is a room, newest first, as the web's
 * ShelfService.GetForPlaceAsync gives them. A photo that isn't of a place, or whose place has gone, is left out.
 * A damaged row only hides itself.
 */
fun shelfPhotosOf(places: Places, photos: List<RawRecord>, placeId: String, space: RecordSpace, zone: TimeZone): List<ShelfPicture> {
    val read = reading(space, zone)
    return photos.mapNotNull { row: RawRecord ->
        try {
            if (!row.isLiveForLinks() || !row.live(read)) return@mapNotNull null
            if (row.data.subjectType() != SubjectType.Place) return@mapNotNull null
            val picture = row.shelfPicture(read)
            if (places.isIn(picture.placeId, placeId)) picture else null
        } catch (_: IllegalArgumentException) {
            null
        }
    }.sortedWith(compareByDescending<ShelfPicture> { it.takenAt }.thenByDescending { it.id })
}
