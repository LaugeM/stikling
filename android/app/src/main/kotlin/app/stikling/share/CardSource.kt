package app.stikling.share

import android.content.Context
import app.stikling.R
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.PropagationType
import app.stikling.propagations.PropagationText
import app.stikling.core.stats.YearPhoto
import app.stikling.core.storage.*
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.numbers.YearMediaAccess
import app.stikling.sharing.ownPhoto
import app.stikling.sharing.previewNames
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.time.Clock
import kotlinx.datetime.*
import kotlinx.serialization.json.*

internal data class CardPhoto(val photo: YearPhoto, val date: String, val small: Boolean = false, val day: LocalDate? = null) {
    val id get() = photo.id
}

internal data class Method(val how: String, val medium: String, val firstSign: LocalDate?)

internal data class CardSource(
    val name: String, val botanical: String?, val words: CardWords,
    val photos: List<CardPhoto>, val cover: String?, val missing: Int, val method: Method? = null,
)

private fun JsonObject.field(key: String) = (webField(key) as? JsonPrimitive)?.contentOrNull

internal fun RawRecord.crop(): YearPhoto {
    val frame = data.webField("frame") as? JsonObject
    fun value(name: String, fallback: Double, range: ClosedFloatingPointRange<Double>) =
        frame?.field(name)?.toDoubleOrNull()?.takeIf { it.isFinite() }?.coerceIn(range) ?: fallback
    return YearPhoto(key.id, value("x", .5, 0.0..1.0), value("y", .5, 0.0..1.0), value("zoom", 1.0, 1.0..4.0))
}

/** Only this subject's own pictures. A link can also show the earlier propagation. */
internal suspend fun readCard(
    context: Context, media: YearMediaAccess, space: RecordSpace, subject: String, propagation: Boolean,
): CardSource {
    media.checkOwner()
    val app = media.app
    val store = app.records.open()
    val zone = TimeZone.currentSystemDefault()
    val today = Clock.System.now().toLocalDateTime(zone).date
    suspend fun live(kind: String, id: String?) = guid(id)?.let { store.find(RecordKey(space, kind, it)) }
        ?.takeUnless { it.isDeleted() }?.data
    val id = checkNotNull(guid(subject))
    val data = checkNotNull(live(if (propagation) "propagations" else "plants", id))
    val unknown = context.getString(R.string.link_screen_name_unknown)
    val plant = context.getString(R.string.link_screen_unnamed_plant)
    val names = previewNames(data, if (propagation) context.getString(R.string.link_screen_unnamed_propagation) else plant, unknown)
    val parent = live("plants", data.field("parentPlantId"))?.let { previewNames(it, plant, unknown).name }
    val from = if (propagation) null else live("propagations", data.field("fromPropagationId"))
    val taken = if (propagation) 0 else store.mentioning(space, "propagations", id).count {
        !it.isDeleted() && guid(it.data.field("parentPlantId")) == id
    }
    val formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(context.resources.configuration.locales[0])
    val type = if (propagation) "Propagation" else "Plant"
    val own = store.forSubject(space, "photos", id).filter { it.ownPhoto(type) }
        .map { it to timestamp(it.data.field("takenAt"), zone) }
        .sortedWith(compareBy({ it.second == null }, { it.second }, { it.first.key.id }))
    val text = context.cardText()
    val photos = own.mapNotNull { (record, time) ->
        fun available(size: PhotoSize) = app.photoCache.fileKey(app.media, space, record.key.id, size, 1080) != null
        val small = !available(PhotoSize.Full)
        if (small && !available(PhotoSize.Thumbnail)) return@mapNotNull null
        val day = time?.toLocalDateTime(zone)?.date
        val date = if (day == null) "" else formatter.format(day.toJavaLocalDate()) + daySuffix(data, propagation, day, text)
        CardPhoto(record.crop(), date, small, day)
    }
    media.checkOwner()
    val method = if (!propagation) null else {
        val kind = data.cardPropagationType()
        val medium = data.cardMedium().takeUnless { it == GrowingMedium.Other }
        val first = data.field(if (kind == PropagationType.Seed) "firstGerminatedOn" else "firstRootOn")
        Method(howStarted(kind.name, parent, text), medium?.let { PropagationText(context.resources).medium(it) }.orEmpty(),
            first?.let { runCatching { LocalDate.parse(it) }.getOrNull() })
    }
    return CardSource(names.name, listOfNotNull(names.latin, names.cultivar?.let { "'$it'" }).joinToString(" ").ifBlank { null },
        cardWords(data, propagation, today, parent, from, taken, text), photos,
        names.coverPhotoId?.takeIf { cover -> photos.any { it.id == cover } } ?: photos.lastOrNull()?.id, own.size - photos.size, method)
}
