package app.stikling.core.shelves

import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.StocktakeAnswer
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.storage.webField
import app.stikling.core.storage.isDeletedByNameOnly
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.math.round

internal fun JsonObject.subjectType(): SubjectType? {
    val token = webField("subjectType") ?: return SubjectType.Plant
    require(token is JsonPrimitive && token != JsonNull)
    return DotNetEnum.parse(token.content, SubjectType.entries, true)
        ?: if (token.content.trim().toIntOrNull() != null) null else throw IllegalArgumentException("Invalid subject type.")
}

internal fun JsonObject.dayAt(key: String): LocalDate {
    val token = webField(key) ?: return LocalDate(1, 1, 1)
    val raw = requireNotNull(token.string)
    return LocalDate.parse(raw).also { require(it.year in 1..9999 && it.toString() == raw) }
}

internal fun <T : Enum<T>> JsonObject.optionalChoice(key: String, entries: List<T>): T? =
    (webField(key) as? JsonPrimitive)?.takeIf { it.isString }?.let { DotNetEnum.parse(it.content, entries) }

/** The caller applies each returned list in order, as one action in the selected collection. */
class ShelfWrites(private val context: WriteContext, private val role: CollectionRole) {
    private val today get() = context.now.toLocalDateTime(context.zone).date

    /** Put one dot on a place photo, without moving or touching the plant or cutting. */
    fun mark(photo: RawRecord?, subject: RawRecord?, type: SubjectType, x: Double, y: Double): RecordWrite.New {
        authorize(context, role, "photoMarks")
        require(photo != null && subject != null)
        listOf(photo).scoped(context, "photos")
        val ownerKind = when (type) {
            SubjectType.Plant -> "plants"
            SubjectType.Propagation -> "propagations"
            else -> throw IllegalArgumentException("Only a plant or propagation can be marked.")
        }
        listOf(subject).scoped(context, ownerKind)
        require(photo.isLiveForLinks() && photo.data.subjectType() == SubjectType.Place && subject.isLiveForLinks())
        photo.data.checkShelfPhoto(context); subject.data.checkShelfSubject(type, context)
        val photoId = id(photo.key.id)
        val subjectId = id(subject.key.id)
        return makeRecord("photoMarks", {
            put("photoId", photoId); put("subjectType", type.name); put("subjectId", subjectId)
            put("x", tidy(x)); put("y", tidy(y))
        }, context.newId(), context)
    }

    /** The web caps the position and rounds to four places, to even at the midpoint. */
    private fun tidy(value: Double): JsonPrimitive {
        val n = if (value.isFinite()) round(value.coerceIn(0.0, 1.0) * 10000.0) / 10000.0 else 0.5
        return if (n == 0.0 || n == 1.0) JsonPrimitive(n.toInt()) else JsonPrimitive(n)
    }

    private fun readMark(row: RawRecord) {
        row.data.requiredGuid("photoId"); row.data.requiredGuid("subjectId"); row.data.subjectType()
        row.data.checkPosition()
        row.data.instant("createdAt", context); row.data.instant("updatedAt", context)
    }

    /** Remove one mark. A missing or already removed mark has no write. */
    fun removeMark(mark: RawRecord?): List<RecordWrite> {
        authorize(context, role, "photoMarks")
        if (mark == null) return emptyList()
        listOf(mark).scoped(context, "photoMarks")
        readMark(mark)
        return if (mark.live(context)) listOf(remove(mark, context)) else emptyList()
    }

    /** Remove just the live dots on this photo. Never delete a photo, plant or cutting. */
    fun removeMarksOfPhoto(photoId: String, marks: List<RawRecord>): List<RecordWrite> {
        authorize(context, role, "photoMarks")
        val key = requireNotNull(guid(photoId))
        return marks.scoped(context, "photoMarks").filter { mark ->
            mark.isLiveForLinks() && mark.data.requiredGuid("photoId") == key
        }.map { mark ->
            // Stale coordinates on another photo (or a tombstone) have no bearing on this deletion.
            readMark(mark)
            remove(mark, context)
        }
    }

    private fun answers(plantId: String, rows: List<RawRecord>): List<RawRecord> {
        val plant = requireNotNull(guid(plantId))
        return rows.scoped(context, "stocktakeEntries").filter { row ->
            val owner = row.data.requiredGuid("plantId")
            val day = row.data.dayAt("on")
            row.data.instant("createdAt", context); row.data.instant("updatedAt", context)
            row.live(context) && !row.data.isDeletedByNameOnly() && owner == plant && today == day
        }
    }

    /** Reuse the newest live entry for this plant today. Equal instants are broken by GUID. */
    fun record(plantId: String, answer: StocktakeAnswer, entries: List<RawRecord>): RecordWrite {
        authorize(context, role, "stocktakeEntries")
        val plant = id(plantId)
        require(today.year in 1..9999 && today != LocalDate(1, 1, 1))
        val row = answers(plant, entries).maxWithOrNull(compareBy<RawRecord> { it.data.instant("updatedAt", context) }
            .thenBy { it.key.id })
        if (row != null) {
            val fields = buildJsonObject {
                if (row.data.optionalChoice("answer", StocktakeAnswer.entries) != answer) put("answer", answer.name)
            }
            return edit(row, fields, context)
        }
        return makeRecord("stocktakeEntries", {
            put("plantId", plant); put("on", today.toString()); put("answer", answer.name)
        }, context.newId(), context)
    }

    /** Clear all the answers for this plant today, not just the one shown on screen. */
    fun clearToday(plantId: String, entries: List<RawRecord>): List<RecordWrite> {
        authorize(context, role, "stocktakeEntries")
        return answers(plantId, entries).map { remove(it, context) }
    }
}
