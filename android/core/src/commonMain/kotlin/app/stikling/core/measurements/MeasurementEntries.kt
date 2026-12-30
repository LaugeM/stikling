package app.stikling.core.measurements

import app.stikling.core.storage.isWebField
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.Mentions
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject

/**
 * The measurement boxes of a note sheet or a correction, as writes. [measurements] and [kinds] are read fresh, and the
 * caller saves the writes together with those of the entry.
 */
class MeasurementEntries(private val c: WriteContext, private val role: CollectionRole, private val danish: Boolean) {
    private val writes = MeasurementWrites(c, role, danish)

    private fun values(entryId: String?, draft: MeasureDraft, measurements: List<RawRecord>, kinds: List<RawRecord>): List<MeasureValue> {
        val stored = entryId?.let { MeasurementForm.byEntry(measurements, c.zone, danish)[it] }.orEmpty()
        val read = MeasurementForm.read(MeasurementForm.ownKinds(kinds, danish), stored, draft)
        require(read.errors.isEmpty()) { "A measurement can't be read." }
        return read.values
    }

    /** Measurements with no note and no photo, as an entry of their own. */
    fun alone(subject: SubjectType, subjectId: String, draft: MeasureDraft, kinds: List<RawRecord>, day: LocalDate?): List<RecordWrite> =
        writes.add(subject, subjectId, values(null, draft, emptyList(), kinds), kinds, day).writes

    /** [note] is the new entry, with the measurements typed beside it after it. */
    fun withNote(note: RecordWrite.New, draft: MeasureDraft, kinds: List<RawRecord>): List<RecordWrite> {
        if (!draft.hasInput) return listOf(note)
        return listOf(note) + writes.set(note.record, values(null, draft, emptyList(), kinds), emptyList(), kinds)
    }

    /** True when the entry has measurements after saving, so a note emptied of its text stays as an entry of them. */
    fun keeps(entryId: String, draft: MeasureDraft, measurements: List<RawRecord>, kinds: List<RawRecord>): Boolean =
        role == CollectionRole.Editor && values(entryId, draft, measurements, kinds).isNotEmpty()

    /**
     * What the boxes change on a corrected entry. [corrected] are the writes of its text and day, which the rows here
     * are read through first. Nothing when no box was touched and the entry is what it was.
     */
    fun correct(
        entry: RawRecord, corrected: List<RecordWrite>, draft: MeasureDraft, measurements: List<RawRecord>, kinds: List<RawRecord>,
    ): List<RecordWrite> {
        if (role != CollectionRole.Editor) return emptyList()
        fun RawRecord.after() = corrected.fold(this) { row, write ->
            if (write is RecordWrite.Edit && write.key == row.key) row.edit(write.edits) else row
        }
        val now = entry.after()
        val becameMeasured = now.data.webField("event").string == "Measured" && entry.data.webField("event").string != "Measured"
        if (!draft.isChanged && !becameMeasured) return emptyList()
        // Ordered as stored: moving the day gives them all the same new time, and the older of two could then win
        val rows = MeasurementForm.newestFirst(MeasurementForm.readable(measurements), c.zone).map { it.after() }
        return writes.set(now, values(entry.key.id, draft, rows, kinds), rows, kinds)
    }
}

/**
 * True when [planned], the writes of a note from [day], is saved as [stored] already, because it went through and the
 * answer was lost. A deleted entry is compared with what it held, so the same note isn't brought back and a changed one
 * isn't lost.
 */
fun isNoteSaved(
    stored: RawRecord, planned: List<RecordWrite>, measurements: List<RawRecord>, day: LocalDate, c: WriteContext,
): Boolean {
    // Its measurements were deleted with it
    val held = if (MeasurementForm.isDeleted(stored)) measurements.map(::undeleted) else measurements
    val rows = planned.filterIsInstance<RecordWrite.New>().map { it.record }
    val entry = rows.first { it.key.kind == "timeline" }.data
    fun date(data: JsonObject, name: String) = timestamp(data.webField(name).string, c.zone)?.toLocalDateTime(c.zone)?.date
    fun values(of: List<RawRecord>) = MeasurementForm.byEntry(of, c.zone, false)[stored.key.id].orEmpty()
        .associate { it.key to it.value.content }
    val on = date(stored.data, "occurredAt")
    // A note of today that is sent again after midnight is still the one that was written
    val sameDay = on == day || day == c.now.toLocalDateTime(c.zone).date && on == date(stored.data, "createdAt")
    // A day to come back is counted from the note's day, so past midnight only whether there is one is compared
    val back = entry.webField("comesBackOn").string
    val had = stored.data.webField("comesBackOn").string
    val sameBack = if (on == day) had == back else (had == null) == (back == null)
    // Re-picking a different plant with the very same name changes the note without changing its words.
    return sameDay && sameBack && Mentions.identities(stored.data) == Mentions.identities(entry) && stored.data.webField("text").string == entry.webField("text").string &&
        values(rows.filter { it.key.kind == "measurements" }) == values(held)
}

private fun undeleted(row: RawRecord) = RawRecord.read(row.key.space, row.key.kind,
    JsonObject(row.data.filterKeys { !it.isWebField("deletedAt") }).toString())
