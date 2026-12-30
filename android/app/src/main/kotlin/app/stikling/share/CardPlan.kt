package app.stikling.share

import app.stikling.core.stats.*
import app.stikling.numbers.YearArtwork
import kotlin.math.roundToInt

internal const val MAX_PHOTOS = 60
internal enum class CardMode { Picture, Pair, Video }
internal enum class Speed(val hold: Long) {
    Slow(1000), Normal(600), Fast(350);
    val fade get() = minOf(200L, hold / 3)
}

/** The first and newest are always present in the starting selection. */
internal fun spread(photos: List<CardPhoto>): List<String> =
    if (photos.size <= MAX_PHOTOS) photos.map { it.id }
    else List(MAX_PHOTOS) { photos[(it.toDouble() * photos.lastIndex / (MAX_PHOTOS - 1)).roundToInt()].id }

internal fun togglePhoto(ids: List<String>, id: String): List<String> = when {
    id in ids -> if (ids.size > 2) ids - id else ids
    ids.size >= MAX_PHOTOS -> ids
    else -> ids + id
}

internal data class CardPlan(val cards: List<YearArtwork>, val speed: Speed) {
    val video get() = cards.size > 1
    val mime get() = if (video) "video/mp4" else "image/jpeg"
    val filename get() = if (video) "stikling-${cards.size}-photos.mp4" else "stikling-1-card.jpg"
    val shots get() = cards.mapIndexed { index, card ->
        YearVideoShot(card.photos.single().id, index * speed.hold, speed.hold + if (index == cards.lastIndex) 1500 else 0)
    }
}

internal fun CardSource.plan(
    mode: CardMode, size: String, speed: Speed, name: String, line: String, picked: List<String>,
): CardPlan {
    val format = YearCardFormat.entries.firstOrNull { it.label == size } ?: YearCardFormat.Square
    val selected = photos.filter { it.id in picked }
    val title = name.trim().ifEmpty { this.name }
    val sentence = line.trim().ifEmpty { null }
    fun draw(group: List<CardPhoto>): YearArtwork {
        val figure = if (group.isEmpty() && words.number != null && words.caption != null)
            YearFigure(words.number, words.caption) else null
        val dates = if (mode == CardMode.Picture) null else
            group.map { it.date }.filter { it.isNotBlank() }.joinToString("  /  ").ifBlank { null }
        val spoken = listOfNotNull(title, botanical, dates, sentence, figure?.let { "${it.value} ${it.caption}" }).joinToString(". ")
        return YearArtwork(YearCardWords("subject", title, sentence, listOfNotNull(figure), spoken, heading = dates),
            group.map { it.photo }, format, botanical, "stikling.app", pin = size == "2:3", requirePhotos = true)
    }
    return CardPlan(if (mode == CardMode.Video) selected.map { draw(listOf(it)) } else listOf(draw(selected)), speed)
}
