package app.stikling.core.shelves

import app.stikling.core.care.SubjectType
import app.stikling.core.lights.RoomScreenEdits
import app.stikling.core.measurements.*
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.storage.*
import app.stikling.core.sync.guid
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.time.Instant

/** A link to a place photo, never an editable entry or a photo owned by this subject. */
data class HistoryShelfPhoto(val id: String, val at: Instant, val day: LocalDate, val point: ShelfPoint, val place: String?)

/** The collection/subject index finds the marks. Fetch metadata only for the distinct photo ids;
 * media bytes are read by the lazy tile, never by the profile loader. All reading roles see the same rows. */
internal suspend fun shelfHistory(
    store: RecordStore, space: RecordSpace, zone: TimeZone, type: SubjectType, subjectId: String,
    knownPlaces: Places? = null,
): List<HistoryShelfPhoto> {
    require(space.owner == RecordOwner.Collection && type in setOf(SubjectType.Plant, SubjectType.Propagation))
    val target = guid(subjectId) ?: return emptyList()
    val ctx = WriteContext(space, MIN_INSTANT, zone, null) { error("A history never makes ids") }
    val marks = store.forSubject(space, "photoMarks", target).scoped(ctx, "photoMarks").readShelfRows { row ->
        if (!row.live(zone) || row.data.idAt("subjectId") != target || row.data.subjectType() != type) null
        else row.shelfMark(ctx)
    }.sortedWith(compareBy(ShelfMarkRow::createdAt, ShelfMarkRow::id)).distinctBy { it.photoId }
    if (marks.isEmpty()) return emptyList()
    val byPhoto = marks.associateBy { it.photoId }
    val pics = store.findMany(space, "photos", byPhoto.keys).scoped(ctx, "photos").readShelfRows { row ->
        if (!row.live(zone) || row.key.id !in byPhoto || row.data.subjectType() != SubjectType.Place) null
        else row.shelfPicture(ctx)
    }
    if (pics.isEmpty()) return emptyList()
    val places = knownPlaces ?: RoomScreenEdits.places(store.list(space, "places"), ctx)
    return pics.sortedWith(compareByDescending<ShelfPicture> { it.takenAt }.thenByDescending { it.id }).map { photo ->
        HistoryShelfPhoto(photo.id, photo.takenAt, photo.day, byPhoto.getValue(photo.id).point, places.nameOf(photo.placeId))
    }
}

// Keep storage and collection checks outside the decoder. A damaged link only hides that row.
private inline fun <T : Any> List<RawRecord>.readShelfRows(decode: (RawRecord) -> T?): List<T> =
    mapNotNull { row ->
        try {
            decode(row)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

/** Merge two already-sorted streams. At a tie, an actual diary entry precedes the shelf photo. */
sealed interface ShelfHistoryRow<out T> {
    data class Written<T>(val entry: T) : ShelfHistoryRow<T>
    data class Shelf(val shot: HistoryShelfPhoto) : ShelfHistoryRow<Nothing>
}
fun <T> mergeShelfHistory(entries: List<T>, photos: List<HistoryShelfPhoto>, time: (T) -> Instant?): List<ShelfHistoryRow<T>> =
    buildList {
        var next = 0
        for (entry in entries) {
            val at = time(entry)
            while (next < photos.size && (at == null || photos[next].at > at)) add(ShelfHistoryRow.Shelf(photos[next++]))
            add(ShelfHistoryRow.Written(entry))
        }
        while (next < photos.size) add(ShelfHistoryRow.Shelf(photos[next++]))
    }
