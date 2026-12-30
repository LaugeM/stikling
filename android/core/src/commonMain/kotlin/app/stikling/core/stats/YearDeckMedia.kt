package app.stikling.core.stats

import app.stikling.core.storage.webField
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** Only photo ids and crop metadata, never image bytes or the private loss list. */
data class YearPhoto(val id: String, val x: Double = .5, val y: Double = .5, val zoom: Double = 1.0)

internal fun yearPhoto(photo: JsonObject): YearPhoto = yearPhotoFrame(photo.id(), photo.webField("frame") as? JsonObject)

/** The same bounded frame in a year card or a photo memory. */
fun yearPhotoFrame(id: String, frame: JsonObject?): YearPhoto {
    fun number(name: String, fallback: Double, range: ClosedFloatingPointRange<Double>) =
        (frame?.webField(name) as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }?.coerceIn(range) ?: fallback
    return YearPhoto(id, number("x", .5, 0.0..1.0), number("y", .5, 0.0..1.0), number("zoom", 1.0, 1.0..4.0))
}

data class YearDeckMedia(
    val title: YearPhoto? = null,
    val quickest: YearPhoto? = null,
    val most: YearPhoto? = null,
    val before: YearPhoto? = null,
    val after: YearPhoto? = null,
    val collage: List<YearPhoto> = emptyList(),
) {
    fun forCard(card: String, collageIds: List<String>): List<YearPhoto> = when (card) {
        "title" -> listOfNotNull(title)
        "quickest-to-root" -> listOfNotNull(quickest)
        "most-photographed" -> listOfNotNull(most)
        "grown" -> listOfNotNull(before, after)
        "collage" -> collageIds.mapNotNull { id -> collage.firstOrNull { it.id == id } }
        else -> emptyList()
    }
}

/** User choices, independent of bitmap availability or the platform's sharing implementation. */
enum class YearCardFormat(val width: Int, val height: Int, val cells: Int, val label: String) {
    Square(1080, 1080, 9, "1:1"),
    Portrait(1080, 1350, 12, "4:5"),
    Story(1080, 1920, 12, "9:16"),
}

fun includedYearCards(cards: List<String>, leftOut: Set<String>) = cards.filterNot { it in leftOut }

fun yearCollage(candidates: List<String>, previous: List<String>, format: YearCardFormat): List<String> {
    val count = minOf(format.cells, candidates.size)
    return if (previous.size == count && previous.distinct().size == count && previous.all { it in candidates }) previous
    else candidates.take(count)
}

fun swapYearPhoto(candidates: List<String>, shown: List<String>, cell: Int): List<String> {
    val current = shown.getOrNull(cell) ?: return shown
    val from = candidates.indexOf(current).takeIf { it >= 0 } ?: return shown
    val next = (1..candidates.size).asSequence().map { candidates[(from + it) % candidates.size] }.firstOrNull { it !in shown }
        ?: return shown
    return shown.toMutableList().apply { set(cell, next) }
}

/** Web's YearVideoPlan: three seconds per card, a longer last card and a short fade. */
data class YearVideoShot(val id: String, val startMillis: Long, val holdMillis: Long)
fun yearVideoShots(included: List<String>): List<YearVideoShot> = included.mapIndexed { i, id ->
    YearVideoShot(id, i * 3000L, if (i == included.lastIndex) 4500L else 3000L)
}
const val YEAR_VIDEO_FADE_MILLIS = 400L
