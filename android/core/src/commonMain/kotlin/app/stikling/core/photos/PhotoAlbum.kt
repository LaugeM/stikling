package app.stikling.core.photos

import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.timeline.*
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.math.round
import kotlinx.serialization.json.*

data class Crop(val x: Double = .5, val y: Double = .5, val zoom: Double = 1.0) {
    companion object {
        fun from(x: Double, y: Double, zoom: Double): Crop {
            fun tidy(v: Double, low: Double, high: Double, fallback: Double) =
                if (v.isFinite()) round(v.coerceIn(low, high) * 1000) / 1000 else fallback
            return Crop(tidy(x, 0.0, 1.0, .5), tidy(y, 0.0, 1.0, .5), tidy(zoom, 1.0, 4.0, 1.0))
        }
    }

    /** A drag is a fraction of the scaled photo, including the part outside the preview, as in frame.js. */
    fun moved(boxWidth: Int, boxHeight: Int, aspect: Double?, dx: Double = 0.0, dy: Double = 0.0): Crop {
        if (boxWidth <= 0 || boxHeight <= 0) return this
        // Keep the chosen centre until the photo loads. Guessing its shape can shift a saved frame.
        val ratio = aspect ?: return this
        val width = zoom * maxOf(boxWidth.toDouble(), boxHeight * ratio)
        val height = zoom * maxOf(boxHeight.toDouble(), boxWidth / ratio)
        fun centre(value: Double, delta: Double, side: Int, pixels: Double): Double {
            val edge = side / (2 * pixels)
            return (value - delta / pixels).coerceIn(edge, 1 - edge)
        }
        return Crop(centre(x, dx, boxWidth, width), centre(y, dy, boxHeight, height), zoom)
    }

    internal fun stored(old: JsonElement?): JsonElement {
        val extra = (old as? JsonObject).orEmpty().filterKeys { key ->
            listOf("x", "y", "zoom").none { key.isWebField(it) }
        }
        if (this == Crop() && extra.isEmpty()) return JsonNull
        return buildJsonObject {
            extra.forEach { (key, value) -> put(key, value) }
            put("x", x); put("y", y); put("zoom", zoom)
        }
    }
}

private fun JsonObject.number(name: String) = (webField(name) as? JsonPrimitive)?.doubleOrNull

fun JsonObject.photoCrop(): Crop? = (webField("frame") as? JsonObject)?.let {
    Crop.from(it.number("x") ?: .5, it.number("y") ?: .5, it.number("zoom") ?: 1.0)
}

fun photoCaption(value: String): String? = buildString {
    var space = false
    for (ch in value) {
        if (DotNetText.isWhiteSpace(ch)) space = isNotEmpty() else {
            if (space) append(' ')
            append(ch)
            space = false
        }
        if (length >= 200) break
    }
}.take(200).trimEnd().ifEmpty { null }

fun comparison(row: List<PlantPicture>) = row.distinctBy { it.id }
    .sortedWith(compareBy<PlantPicture> { it.takenAt }.thenBy { it.id })

data class PhotoPair(val first: String, val second: String, val firstActive: Boolean)

fun firstPair(ordered: List<PlantPicture>, viewed: String): PhotoPair? {
    if (ordered.size < 2 || ordered.none { it.id == viewed }) return null
    val first = ordered.first().id
    return PhotoPair(first, if (first == viewed) ordered.last().id else viewed, first == viewed)
}

data class PhotoMark(val id: String, val shape: HistoryMarkupShape, val points: MarkPoints, val label: String?, val version: String)
/** Pixel positions on the fitted image: web markups point at the first saved handle, away from the second. */
data class ImagePoint(val x: Double, val y: Double)
data class ArrowHead(val tip: ImagePoint, val wingA: ImagePoint, val wingB: ImagePoint)

fun MarkPoints.arrowHead(width: Double, height: Double, maxHead: Double): ArrowHead {
    val tip = ImagePoint(x1 * width, y1 * height)
    val dx = (x2 - x1) * width
    val dy = (y2 - y1) * height
    val length = kotlin.math.hypot(dx, dy)
    if (length == 0.0) return ArrowHead(tip, tip, tip)
    val scale = minOf(maxHead, length * .35) / length
    val hx = dx * scale
    val hy = dy * scale
    return ArrowHead(tip, ImagePoint(tip.x + hx + hy * .5, tip.y + hy - hx * .5),
        ImagePoint(tip.x + hx - hy * .5, tip.y + hy + hx * .5))
}

data class PhotoDetails(
    val version: String, val cover: String?, val canChange: Boolean, val canRemove: Boolean,
    val reference: Boolean, val description: String?, val frame: Crop, val marks: List<PhotoMark>,
    val aspect: Double?,
)

sealed interface PhotoAction {
    data class Describe(val text: String) : PhotoAction
    data class Frame(val crop: Crop) : PhotoAction
    data object Cover : PhotoAction
    data class Move(val toReferences: Boolean) : PhotoAction
    data object Delete : PhotoAction
    data class Draw(val shape: HistoryMarkupShape, val points: MarkPoints, val label: String?, val id: String) : PhotoAction
    data class Adjust(val id: String, val points: MarkPoints?, val label: String?) : PhotoAction
}

class PhotoChanged(val version: String) : Exception()

private fun RawRecord.viewerMark(): PhotoMark? {
    val shape = DotNetEnum.parse(data.webField("shape").string ?: return null, HistoryMarkupShape.entries) ?: return null
    fun point(field: String) = data.number(field)?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
    return PhotoMark(key.id, shape, MarkPoints(point("x1"), point("y1"), point("x2"), point("y2")),
        data.text("label"), data.text("updatedAt").orEmpty())
}

/** Saved marks in their paint order, including on pot photos which do not offer a markup editor. */
suspend fun RecordStore.visiblePhotoMarks(photo: RecordKey): List<PhotoMark> {
    require(photo.kind == RecordKinds.photos.name)
    val zone = kotlinx.datetime.TimeZone.currentSystemDefault()
    return mentioning(photo.space, "photoMarkups", photo.id).filter {
        it.key.space == photo.space && it.key.kind == "photoMarkups" && !it.isDeleted() && it.data.idAt("photoId") == photo.id
    }.mapNotNull { raw ->
        raw.viewerMark()?.let { timestamp(raw.data.webField("createdAt").string, zone) to it }
    }.sortedBy { it.first }.map { it.second }
}

/** The subject comes from the open profile. A link to another subject's photo never gives write access. */
class PhotoAlbum(
    private val store: RecordStore, private val owner: RecordKey, private val role: CollectionRole,
    private val person: String?,
) {
    private val type = when (owner.kind) {
        RecordKinds.plants.name -> SubjectType.Plant
        RecordKinds.propagations.name -> SubjectType.Propagation
        else -> error("A profile must be a plant or propagation.")
    }

    private fun belongs(row: RawRecord) = row.data.subjectId() == owner.id &&
        DotNetEnum.parse(row.data.webField("subjectType").string ?: "Plant", SubjectType.entries, true) == type

    private suspend fun all() = store.forSubject(owner.space, "photos", owner.id).filter(::belongs)

    private suspend fun marks(id: String) = store.mentioning(owner.space, "photoMarkups", id)
        .filter { !it.isDeleted() && it.data.idAt("photoId") == id }

    private suspend fun photo(id: String) = requireNotNull(store.find(RecordKey(owner.space, "photos", id)))
        .also { require(!it.isDeleted() && belongs(it)) }

    private fun mayChange(row: RawRecord) = HelperSync.maySend("photos", row.json, person.orEmpty(), role)

    suspend fun details(id: String): PhotoDetails {
        val row = photo(id)
        val change = mayChange(row)
        val visibleMarks = store.visiblePhotoMarks(row.key)
        val width = row.data.number("width")
        val height = row.data.number("height")
        val aspect = if (width != null && height != null && width > 0 && height > 0) width / height else null
        return PhotoDetails(row.data.text("updatedAt").orEmpty(), store.find(owner)?.data?.idAt("coverPhotoId"),
            change, change && row.data.idAt("receivedHistoryId") == null, row.data.bool("isReference") == true,
            row.data.text("description"), row.data.photoCrop() ?: Crop(), visibleMarks, aspect?.takeIf { it.isFinite() && it > 0 })
    }

    /** Read again under the same lock as a pull. Only the metadata and dependent history lines change. */
    suspend fun save(id: String, action: PhotoAction, expected: String, c: WriteContext, danish: Boolean, current: () -> Boolean) {
        require(c.space == owner.space && c.createdBy == person && owner.space.owner == RecordOwner.Collection)
        store.withPullLock {
            check(current())
            val subject = requireNotNull(store.find(owner))
            require(!subject.isDeleted())
            val row = photo(id)
            require(mayChange(row))
            val editor = role == CollectionRole.Editor
            val cover = subject.data.idAt("coverPhotoId")
            val reference = row.data.bool("isReference") == true
            val writes = mutableListOf<RecordWrite>()
            fun choose(value: String?) {
                require(editor)
                writes += edit(subject, buildJsonObject { put("coverPhotoId", JsonPrimitive(value)) }, c)
            }
            fun verify(version: String) {
                if (version != expected) throw PhotoChanged(version)
            }
            val markup = HistoryPhotoMarkup(c, role)
            when (action) {
                is PhotoAction.Adjust -> {
                    require(editor)
                    val rows = marks(id)
                    val original = rows.singleOrNull { it.key.id == action.id } ?: throw PhotoChanged("")
                    verify(original.data.text("updatedAt").orEmpty())
                    if (action.points == null) writes += markup.remove(rows, action.id) else {
                        val move = markup.move(rows, action.id, action.points).writes
                        if (move.isEmpty()) return@withPullLock
                        writes += move
                        writes += markup.setLabel(rows, action.id, action.label).writes
                    }
                }
                is PhotoAction.Draw -> {
                    require(editor)
                    val markId = requireNotNull(guid(action.id))
                    // An interrupted save can leave the same draft on screen after its mark was committed.
                    val saved = store.find(RecordKey(owner.space, "photoMarkups", markId))
                    if (saved != null) {
                        require(saved.isDeleted() || saved.data.idAt("photoId") == id)
                        // The same drawing again keeps a deletion, and never makes another mark.
                        val before = saved.viewerMark()
                        if (before != null && action.shape == before.shape && action.points.tidy() == before.points &&
                            markup.tidyLabel(action.label) == before.label) return@withPullLock
                        // The draft was changed after that save. What somebody did to the mark since is asked about first.
                        val now = saved.data.text("updatedAt").orEmpty()
                        if (saved.isDeleted() || now != saved.data.text("createdAt")) verify(now)
                        val drawn = markup.redraw(saved, id, action.shape, action.points, action.label)
                        if (drawn.isEmpty()) return@withPullLock
                        writes += drawn
                    } else {
                        val added = HistoryPhotoMarkup(c.copy(newId = { markId }), role).add(id, action.shape, action.points, action.label)
                        if (added.writes.isEmpty()) return@withPullLock
                        writes += added.writes
                    }
                }
                is PhotoAction.Frame, is PhotoAction.Describe -> {
                    val fields = buildJsonObject {
                        if (action is PhotoAction.Describe) {
                            val original = row.data.text("description")
                            val next = photoCaption(action.text)
                            if (next == original || next.orEmpty() == expected) return@withPullLock
                            verify(original.orEmpty())
                            put("description", JsonPrimitive(next))
                        } else {
                            val original = row.data.photoCrop() ?: Crop()
                            val frame = (action as PhotoAction.Frame).crop
                            val next = Crop.from(frame.x, frame.y, frame.zoom)
                            if (next == original) return@withPullLock
                            verify(original.toString())
                            put("frame", next.stored(row.data.webField("frame")))
                        }
                    }
                    writes += edit(row, fields, c)
                }
                PhotoAction.Cover -> {
                    require(editor && !reference)
                    if (cover == id) return@withPullLock
                    verify(cover.orEmpty())
                    choose(id)
                }
                is PhotoAction.Move, PhotoAction.Delete -> {
                    require(row.data.idAt("receivedHistoryId") == null)
                    // A pull can have completed the requested move while the confirmation was open.
                    if (action is PhotoAction.Move && action.toReferences == reference) return@withPullLock
                    verify(row.data.text("updatedAt").orEmpty())
                    val history = HistoryWrites(c, role, danish)
                    val entries = store.forSubject(owner.space, "timeline", owner.id)
                    if (action == PhotoAction.Delete) {
                        val deletion = remove(row, c)
                        writes += deletion
                        val deleted = row.edit(deletion.edits)
                        // A line may also show photos belonging to another subject.
                        val linked = entries.filter { entry ->
                            (entry.data.webField("photoIds") as? JsonArray)?.any { guid(it.string) == id } == true
                        }
                        val ids = linked.flatMap { entry ->
                            (entry.data.webField("photoIds") as JsonArray).filterNot { it == JsonNull }.map { requireNotNull(guid(it.string)) }
                        }.toSet()
                        val photos = store.findMany(owner.space, "photos", ids - id) + deleted
                        val lines = linked.map { it.key.id }.toSet()
                        val measurements = store.select(owner.space, "measurements") {
                            it.takeIf { record -> guid(record.data.webField("entryId").string) in lines }
                        }
                        writes += history.removeEmptiedEntries(owner.id, id, linked, photos, measurements, asNotes = !editor)
                        if (editor && cover == id) choose(null)
                    } else {
                        val move = edit(row, buildJsonObject { put("isReference", !reference) }, c)
                        writes += move
                        if (reference) {
                            writes += history.ensureOnHistory(row.edit(move.edits), entries, asNote = !editor)
                            if (editor && all().none { it.key.id == cover && !it.isDeleted() && it.data.bool("isReference") != true }) choose(id)
                        } else if (editor && cover == id) {
                            choose(all().filterNot { it.key == row.key || it.isDeleted() || it.data.bool("isReference") == true }
                                .maxByOrNull { timestamp(it.data.text("takenAt"), c.zone) ?: kotlin.time.Instant.DISTANT_PAST }?.key?.id)
                        }
                    }
                }
            }
            require(writes.isNotEmpty())
            val changed = linkedMapOf<RecordKey, RawRecord>()
            for (write in writes) when (write) {
                is RecordWrite.New -> {
                    require(store.find(write.record.key) == null)
                    changed[write.record.key] = write.record
                }
                is RecordWrite.Edit -> changed[write.key] =
                    (changed[write.key] ?: requireNotNull(store.find(write.key))).editToSave(write.edits)
            }
            check(current())
            store.saveLocal(changed.values.toList())
        }
    }
}
