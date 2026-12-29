package app.stikling.core.maps

import app.stikling.core.rooms.MapBook
import app.stikling.core.rooms.MapColourReader
import kotlinx.datetime.LocalDate

/** One request drives the key, drawing and list. A new store revision can change light or care
 * without changing any furniture or subjects. Plain maps need none of those queries. */
data class MapColourRead(
    val book: MapBook, val room: String, val day: LocalDate, val revision: Long, val attempt: Int,
) {
    suspend fun load(reader: MapColourReader) = reader.load(book, room, day)

    companion object {
        fun forRoom(paint: MapPaint, book: MapBook, room: String, day: LocalDate,
            revision: Long, attempt: Int): MapColourRead? =
            if (paint == MapPaint.Plants) null else MapColourRead(book, room, day, revision, attempt)
    }
}
