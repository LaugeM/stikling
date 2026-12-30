package app.stikling.core.timeline

import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineKind
import app.stikling.core.fields.FieldNames
import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.plantform.formEpoch
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.tidy.deletedTogether
import app.stikling.core.today.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*

// RawRecord keys use the canonical id. Never apply a patch to another record when the web spelling disagrees.
internal fun List<RawRecord>.historyRows(c: WriteContext, kind: String): List<RawRecord> = scoped(c,kind).also { rows ->
    require(rows.all { it.key.id == it.data.idAt("id") }) { "The stored id does not match the record key." }
}

/** Plan edits against one collection. The caller applies the list only after the method returns. */
class HistoryWrites(private val c: WriteContext, private val role: CollectionRole, private val danish: Boolean = false) {
    init { require(c.space.owner == RecordOwner.Collection) }

    private val today get() = c.now.toLocalDateTime(c.zone).date

    private fun <T : Enum<T>> enumValue(data: JsonObject, field: String, choices: List<T>): T? {
        val raw = data.webField(field) ?: return choices.first()
        val token = requireNotNull(raw as? JsonPrimitive)
        // The standard enum converter accepts undefined Int32 values, but not unrecognised names.
        val number = token.content.trim().toIntOrNull()
        if (number != null) return choices.getOrNull(number)
        return requireNotNull(DotNetEnum.parse(token.content, choices, ignoreCase = true)) {
            "The stored $field cannot be read."
        }
    }

    private fun entry(row: RawRecord) {
        listOf(row).historyRows(c, "timeline")
        // The web service receives a deserialized entry, including both optional dates.
        row.data.day("comesBackOn")
        row.data.day("cameBackDoneOn")
    }

    private fun JsonObject.day(field: String) = text(field)?.let {
        require(it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")))
        LocalDate.parse(it).also { date -> require(date.year in 1..9999) }
    }

    private fun JsonObject.flag(name: String): Boolean {
        require(webField(name) != JsonNull) { "A photo flag cannot be null." }
        return bool(name) ?: false
    }

    private fun photoIds(row: RawRecord): List<String> {
        val raw = row.data.webField("photoIds")?.takeUnless { it == JsonNull } ?: return emptyList()
        return requireNotNull(raw as? JsonArray).filterNot { it == JsonNull }.map { requireNotNull(guid(it.string)) }
    }

    private fun change(row: RawRecord, fields: JsonObject, delete: Boolean = false): RecordWrite.Edit {
        val write = if (delete) remove(row, c) else edit(row, fields, c, firstSave = false)
        val after = row.edit(write.edits)
        require(HelperSync.maySend(row.key.kind, row.json, c.createdBy.orEmpty(), role) &&
            HelperSync.maySend(row.key.kind, after.json, c.createdBy.orEmpty(), role))
        return write
    }

    fun setComesBack(row: RawRecord, day: LocalDate?): List<RecordWrite> {
        entry(row)
        require(row.live(c))
        val next = day.takeIf { enumValue(row.data, "kind", TimelineKind.entries) == TimelineKind.Note }
        if (row.data.day("comesBackOn") == next) return emptyList()
        require(next == null || next > today && next.year in 1..9999)
        return listOf(change(row, buildJsonObject { put("comesBackOn", JsonPrimitive(next?.toString())); put("cameBackDoneOn", JsonNull) }))
    }

    fun markCameBackDone(row: RawRecord): List<RecordWrite> {
        entry(row)
        return listOf(change(row, buildJsonObject { put("cameBackDoneOn", today.toString()) }))
    }

    fun bringBackAgain(row: RawRecord): List<RecordWrite> {
        entry(row)
        val day = row.data.day("comesBackOn") ?: return emptyList()
        var next = day
        do {
            require(next.year < 9999) { "The next reminder falls outside the calendar." }
            next = next.plus(1, DateTimeUnit.YEAR)
        } while (next <= today)
        return listOf(change(row, buildJsonObject { put("comesBackOn", next.toString()); put("cameBackDoneOn", JsonNull) }))
    }

    fun setPhotoHiddenFromPublicPage(photo: RawRecord, hidden: Boolean): List<RecordWrite> {
        listOf(photo).historyRows(c,"photos")
        if (hidden == photo.data.flag("hiddenFromPublicPage")) return emptyList()
        return listOf(change(photo, buildJsonObject { put("hiddenFromPublicPage", hidden) }))
    }

    fun ensureOnHistory(photo: RawRecord, entries: List<RawRecord>, asNote: Boolean = false): List<RecordWrite> {
        listOf(photo).historyRows(c,"photos")
        entries.historyRows(c,"timeline")
        if (!photo.live(c) || photo.data.flag("isReference")) return emptyList()
        val type = enumValue(photo.data, "subjectType", SubjectType.entries)
        if (type != SubjectType.Plant && type != SubjectType.Propagation) return emptyList()
        val subject = requireNotNull(photo.data.idAt("subjectId"))
        if (entries.any { it.live(c) && it.data.idAt("subjectId") == subject && photo.key.id in photoIds(it) }) return emptyList()
        // A reference without a line needs one. A helper can send only a note of their own.
        require(role == CollectionRole.Editor || asNote && role == CollectionRole.Helper &&
            HelperSync.maySend("photos", photo.json, c.createdBy.orEmpty(), role))
        val at = photo.data.instant("takenAt", c)
        val raw = photo.data.text("takenAt").orEmpty().substringAfter('T',"")
        val sign = raw.indexOfFirst { it == '+' || it == '-' }
        val offset = when {
            at == formEpoch || raw.endsWith("Z") -> UtcOffset.ZERO
            sign >= 0 -> UtcOffset.parse(raw.substring(sign).let { if (it.length == 3) "$it:00" else it })
            else -> c.zone.offsetAt(at)
        }
        val moment = PlantLogMoment(if (at == formEpoch) c.now else at, offset)
        return PlantLogWrites(c, role).addPhotos(subject, listOf(PlantLogPhoto(photo.key.id, moment)), asNotes = asNote, subjectType = requireNotNull(type))
    }

    fun removeEmptiedEntries(subjectId: String, photoId: String, entries: List<RawRecord>, photos: List<RawRecord>,
            measurements: List<RawRecord>, asNotes: Boolean = false): List<RecordWrite> {
        val subject = id(subjectId)
        val target = id(photoId)
        val live = entries.historyRows(c,"timeline").filter { it.live(c) && it.data.idAt("subjectId") == subject }
            .sortedWith(compareByDescending<RawRecord> { it.data.instant("occurredAt", c) }.thenByDescending { it.data.instant("createdAt", c) })
        val photoRows = photos.historyRows(c,"photos").associateBy { it.key.id }
        measurements.historyRows(c,"measurements")
        val deleted = mutableSetOf<RecordKey>()
        val writes = live.mapNotNull { row ->
            // A helper may own the photo without owning the line it was added to.
            if (role == CollectionRole.Helper && !HelperSync.maySend("timeline", row.json, c.createdBy.orEmpty(), role)) return@mapNotNull null
            val ids = photoIds(row)
            if (target !in ids || !row.data.text("text").orEmpty().all(DotNetText::isWhiteSpace)) return@mapNotNull null
            if (ids.any { photoRows[it]?.live(c) == true }) return@mapNotNull null
            val held = measurements.filter { it.live(c) && it.data.idAt("entryId") == row.key.id }.mapNotNull { measure(it.data) }
            when {
                held.isEmpty() -> change(row, buildJsonObject {}, delete = true).also { deleted += row.key }
                asNotes -> change(row, buildJsonObject { put("photoIds", JsonArray(emptyList())); put("kind", "Note") })
                else -> change(row, measuredLine(held, danish))
            }
        }
        if (deleted.isEmpty()) return writes
        // The photo was deleted just before its entries
        val together = deletedTogether(writes.filter { it.key in deleted }, c, listOfNotNull(photoRows[target]))
        val dated = together.associateBy { it.key }
        return writes.map { dated[it.key] ?: it } + together.filter { it.key !in deleted }
    }

    internal data class Held(val kind: MeasureKind?, val ownName: String, val length: Boolean, val amount: MeasurementAmount)
    private fun storedAmount(raw: JsonPrimitive): MeasurementAmount {
        // Stock's web decimal reader rounds once to even using digits, but returns a display
        // string. Preserve the source scale, capped by System.Decimal, in the new history argument.
        val text = raw.content
        val expAt = text.indexOfFirst { it == 'e' || it == 'E' }
        val end = if (expAt < 0) text.length else expAt
        val mantissa = text.substring(0,end)
        val point = mantissa.indexOf('.')
        // The web reader rounds this exact midpoint upward when the discarded five is the
        // thirtieth significant digit. Pass that observed sticky tail to the shared rounder.
        val significant = mantissa.trimStart('+','-').replace(".", "").trimStart('0')
        val effective = if (significant.getOrNull(29) == '5' && significant.drop(30).all { it == '0' }) {
            JsonPrimitive(mantissa + (if (point < 0) ".1" else "1") + text.substring(end))
        } else raw
        val rounded = requireNotNull(storedDecimal(effective)) { "The stored measurement needs a decimal." }
        val fractionLength = if (point < 0) 0 else end - point - 1
        val exponent = if (expAt < 0) 0L else text.substring(expAt + 1).let {
            it.toLongOrNull()?.coerceIn(-Int.MAX_VALUE.toLong(), Int.MAX_VALUE.toLong())
                ?: if (it.startsWith('-')) -Int.MAX_VALUE.toLong() else Int.MAX_VALUE.toLong()
        }
        val scale = (fractionLength.toLong() - exponent).coerceIn(0,28).toInt()
        val withScale = if (scale == 0) rounded else rounded.substringBefore('.') + "." +
            rounded.substringAfter('.', "").padEnd(scale,'0')
        // Drops trailing zeroes only when needed to fit the 96-bit coefficient.
        return MeasurementAmount.readStored(JsonPrimitive(withScale))
    }

    private fun measure(data: JsonObject): Held? {
        val value = storedAmount(requireNotNull((data.webField("value") ?: JsonPrimitive(0)) as? JsonPrimitive))
        val kind = data.webField("kind").string?.let { DotNetEnum.parse(it, MeasureKind.entries) }
        if (kind == null && data.idAt("ownKindId") == null) return null
        return Held(kind, data.text("ownKindName").orEmpty(), kind?.let { it != MeasureKind.Leaves } ?: (data.bool("ownKindIsLength") ?: false), value)
    }

    internal companion object {
        // MeasurementWrites.line is private and consumes planned changes, not stored measurements.
        internal fun measuredLine(values: List<Held>, danish: Boolean): JsonObject {
            // A stable culture sort keeps equally collated names in input order without changing their spelling.
            val collator = FieldNames(danish)
            val sorted = values.groupBy { it.kind?.ordinal ?: Int.MAX_VALUE }.entries.sortedBy { it.key }.flatMap { (_, group) ->
                val sameNames = group.groupBy { it.ownName }.mapValues { it.value.iterator() }
                collator.sorted(group.map { it.ownName }).map { sameNames.getValue(it).next() }
            }
            fun arg(text: String? = null, tag: String? = null, number: JsonElement = JsonNull) = buildJsonObject {
                put("text",JsonPrimitive(text)); put("enum",JsonPrimitive(tag)); put("enums",JsonNull); put("number",number); put("day",JsonNull)
            }
            val args = sorted.flatMap { m -> listOf(
                if (m.kind == null) arg(text=m.ownName) else arg(tag="MeasureKind."+m.kind.name),
                arg(number=m.amount.json), arg(tag=if(m.length) "MeasureUnit.Length" else "MeasureUnit.Count")) }
            val english = sorted.joinToString(", ",prefix="Measured: ") { m ->
                val number = if (m.amount.fraction.length <= 1) m.amount.display else {
                    // Stored historical values need not have the one-decimal form a new measurement would get.
                    val absolute = MeasurementAmount.readStored(JsonPrimitive(m.amount.display.removePrefix("-")))
                    val rounded = absolute.forUnit(true).display
                    if (m.amount.negative && rounded != "0") "-"+rounded else rounded
                }
                val shown = number + if(m.length) " cm" else ""
                when(m.kind) {
                    MeasureKind.Height -> "$shown tall"
                    MeasureKind.Width -> "$shown wide"
                    MeasureKind.RootLength -> "$shown of roots"
                    MeasureKind.Leaves -> if(m.amount.display == "1") "1 leaf" else "$shown leaves"
                    null -> "${m.ownName} $shown"
                }
            }
            return buildJsonObject {
                put("photoIds",JsonArray(emptyList())); put("kind","Change"); put("event","Measured")
                put("text",english); put("lines",JsonArray(listOf(buildJsonObject { put("key","Measured"); put("args",JsonArray(args)) })))
            }
        }
    }
}
