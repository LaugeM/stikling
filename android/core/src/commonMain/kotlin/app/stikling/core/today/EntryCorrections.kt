package app.stikling.core.today

import app.stikling.core.care.SubjectType
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.EditShape
import app.stikling.core.edits.isGone
import app.stikling.core.edits.same
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.measurements.MeasurementEntries
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.setEdits
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.timeline.BringBackChoice
import app.stikling.core.timeline.MentionTarget
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

/**
 * What a correction's sheet showed of the fields that were changed in it, from before they were changed. The rest is null,
 * and follows what is stored. A measurement box that is typed in keeps its own in [MeasureDraft.before].
 *
 * An entry needs a text or a measurement, so what the sheet showed of those is here also when something else was changed.
 *
 * @param untouchedText The text the sheet showed when something else was changed, for a text that wasn't.
 * @param mentions The mentions of the text that is here.
 * @param measures The values the sheet showed as they were stored, by the key of their box.
 */
@Serializable
data class NoteShown(
    val text: String? = null, val day: LocalDate? = null, val bringBack: BringBackChoice? = null, val untouchedText: String? = null,
    val mentions: List<JsonObject>? = null, val measures: Map<String, String>? = null,
)

/** An entry as the sheet that corrects it last read it, with its measurements, which are deleted with it. */
data class OpenedEntry(val row: RawRecord, val measurements: List<RawRecord> = emptyList()) {
    companion object {
        /** [measurements] can be all of them. */
        fun of(row: RawRecord, measurements: List<RawRecord>) = OpenedEntry(row, measurements.filter {
            !it.data.isGone() && guid(it.data.webField("entryId").string) == row.key.id
        })
    }
}

/** What is wrong with a corrected entry when what was typed is put together with a newer version of it. */
enum class NoteReason { NeedsText, NeedsMeasurement, NeedsTextToComeBack }

/**
 * EntryEdit in the web app: the correction of a note, or of an entry of photos or measurements, put together with what was
 * changed elsewhere while its sheet was open.
 */
class NoteCorrections(private val context: WriteContext, private val role: CollectionRole, private val danish: Boolean) {
    // A name in a text is only a link with its mention, so they go together
    private val shape = EditShape(groups = listOf(listOf(TEXT, MENTIONS)), keyed = setOf(MEASUREMENTS))

    /**
     * [text], [day] and [bringBack] are what the sheet says over the entry as it is stored now, and [was] is what it showed
     * before the changed ones were changed. [bringBack] is null to leave the day it comes back. [records] is a fresh read of
     * the collection's photos and measurements. [stored] is null or deleted when the entry is gone, and then it is made
     * from [opened]. Null when nothing of it would be left to bring back.
     */
    fun correct(
        subject: SubjectType, subjectId: String, stored: RawRecord?, opened: OpenedEntry?, text: String?, day: LocalDate,
        bringBack: BringBackChoice?, measures: MeasureDraft, was: NoteShown, records: List<RawRecord>, kinds: List<RawRecord>,
        answers: EditAnswers, picked: List<JsonObject>? = null,
    ): List<RecordWrite>? {
        val gone = stored == null || stored.data.isGone()
        if (gone) {
            // Its photos are deleted with it and don't come back, so an entry of only those has nothing to come back with
            if (opened == null) return null
            if (role == CollectionRole.Helper && stored != null)
                require(HelperSync.maySend(stored.key.kind, stored.json, context.createdBy.orEmpty(), role))
            val typed = role == CollectionRole.Editor && measures.hasInput
            if (cleanCareText(text) == null && opened.measurements.isEmpty() && !typed) return null
        }
        val base = EditBase.of(stored, opened?.row ?: checkNotNull(stored), answers, context)
        val back = if (!base.comesBack || role != CollectionRole.Editor) emptyList() else checkNotNull(opened).measurements.map { row ->
            EditBase.of(records.find { it.key == row.key }, row, answers, context)
        }
        val rows = records.filter { row -> back.none { it.row.key == row.key } } + back.map { it.row }
        val writes = plan(subject, subjectId, base.row, text, day, bringBack, measures, was, rows, kinds, answers, picked)
        return (listOf(base) + back).fold(writes) { all, one -> one.writes(all, context) }
    }

    private fun plan(
        subject: SubjectType, subjectId: String, row: RawRecord, text: String?, day: LocalDate, bringBack: BringBackChoice?,
        measures: MeasureDraft, was: NoteShown, records: List<RawRecord>, kinds: List<RawRecord>, answers: EditAnswers, picked: List<JsonObject>?,
    ): List<RecordWrite> {
        val today = context.now.toLocalDateTime(context.zone).date
        val isEditor = role == CollectionRole.Editor
        val log = PlantLogWrites(context, role)
        val entries = MeasurementEntries(context, role, danish)
        val measurements = records.filter { it.key.kind == MEASUREMENTS }
        val data = row.dataAsRead()
        val isMeasured = data.isMeasuredEntry()
        val hasPhotos = log.hasPhotos(row, records)

        // Compared as the boxes show them, so a length in inches isn't another value for being rounded
        val held = MeasurementForm.byEntry(measurements, context.zone, danish)[row.key.id].orEmpty()
        val own = MeasurementForm.ownKinds(kinds, danish)
        val draft = if (isEditor) measures else MeasureDraft()
        val read = MeasurementForm.read(own, held, draft)
        require(read.errors.isEmpty()) { "A measurement can't be read." }
        val lengths = MeasurementForm.fields(own, held, draft).associate { it.key to it.length }
        fun shown(key: String, value: JsonPrimitive) =
            key to JsonPrimitive(MeasurementForm.shown(lengths[key] == true, value, draft.inches, draft.danish))
        val newerValues = held.associate { shown(it.key, it.value) }
        val typedValues = read.values.associateBy { it.kind?.name ?: it.ownKindId.orEmpty() }.filterKeys { it in draft.typed }
        // One of a kind that is gone can't be written again, so it isn't offered
        val shownValues = was.measures?.filterKeys { it in lengths }
        val openedValues = (shownValues?.entries?.associate { shown(it.key, JsonPrimitive(it.value)) } ?: newerValues).toMutableMap()
        val myValues = openedValues - draft.typed.keys + typedValues.entries.associate { shown(it.key, it.value.value) }
        for (key in draft.typed.keys) draft.before[key]?.let {
            if (it.isBlank()) openedValues -= key else openedValues[key] = JsonPrimitive(it)
        }

        // The line of an entry of measurements is written by the app
        val newerText = if (isMeasured) null else cleanCareText(data["text"].string)
        val newerDay = requireNotNull(timestamp(data["occurredAt"].string, context.zone)).toLocalDateTime(context.zone).date
        val newerBack = data["comesBackOn"].string
        val isTextTyped = was.text != null || was.untouchedText == null
        val myText = when {
            !isTextTyped -> cleanCareText(was.untouchedText)
            isMeasured && was.text == null -> null
            else -> cleanCareText(text)
        }
        val openedText = if (was.text == null && was.untouchedText == null) newerText else cleanCareText(was.text ?: was.untouchedText)
        val stored = Mentions.stored(row.data)
        // As they are stored now where they are the same, so a text without a conflict is saved as it always is
        fun current(one: JsonObject): JsonObject {
            val target = MentionTarget.read(one)
            return stored.find { same(it, one) || target != null && target == MentionTarget.read(it) &&
                it.webField("name").string == one.webField("name").string } ?: one
        }
        // The form edits links, not their extension fields. Keep those from the latest matching link.
        val shownMentions = was.mentions?.map(::current) ?: stored
        // The person took the text out, so the day goes with it
        val clears = isEditor && !isMeasured && isTextTyped && myText == null && newerText != null
        val myBack = if (clears) null else if (bringBack == null) newerBack else bringBack.resolve(day, today)?.toString()

        fun form(words: String?, mentions: List<JsonObject>, on: LocalDate, comes: String?, values: Map<String, JsonElement>) = buildJsonObject {
            put(TEXT, JsonPrimitive(words))
            put(MENTIONS, JsonArray(Mentions.keep(words, mentions)))
            put(DAY, JsonPrimitive(on.toString()))
            put(COMES_BACK, JsonPrimitive(comes))
            put(MEASUREMENTS, JsonObject(values))
        }
        val newer = form(newerText, stored, newerDay, newerBack, newerValues)
        val mine = form(myText, picked?.map(::current) ?: shownMentions, day, myBack, myValues)
        val openedDay = was.day ?: newerDay
        val opened = form(openedText, shownMentions, openedDay,
            if (was.bringBack == null) newerBack else was.bringBack.resolve(openedDay, today)?.toString(), openedValues)

        fun wrong(wanted: JsonObject): List<NoteReason> {
            if (wanted[TEXT].string != null) return emptyList()
            val hasValues = isEditor && (wanted[MEASUREMENTS] as JsonObject).isNotEmpty()
            if (!hasPhotos && !hasValues) {
                // One stored without values can still get another day
                if (isMeasured && held.isEmpty() && !draft.hasInput) return emptyList()
                return listOf(if (isMeasured) NoteReason.NeedsMeasurement else NoteReason.NeedsText)
            }
            // Only a note comes back, and without text the entry becomes one of photos or measurements. That is fine when the
            // person took the text out, but not for a day somebody picked while the text was taken out elsewhere
            val comes = wanted[COMES_BACK].string
            val staysNote = hasPhotos && (!isEditor || data["kind"].string.equals("Note", ignoreCase = true) && newerText == null &&
                wanted[DAY].string == newerDay.toString())
            val asTyped = myText == null && comes == myBack
            return if (staysNote || asTyped || comes == null || comes == opened[COMES_BACK].string) emptyList()
                else listOf(NoteReason.NeedsTextToComeBack)
        }
        val wanted = shape.merge(opened, mine, newer, answers, errors = ::wrong)

        val words = wanted[TEXT].string
        // Its text was taken out elsewhere, which left its measurements. With text it is a note again
        val turned = if (!isMeasured || words == null) emptyList() else
            row.data.setEdits("kind", JsonPrimitive("Note")) + listOf("event", "lines", "text").flatMap { row.data.setEdits(it, JsonNull) }
        val from = if (turned.isEmpty()) row else row.edit(turned)

        val values = wanted[MEASUREMENTS] as JsonObject
        val kept = draft.copy(typed = draft.typed.filterKeys { same(values[it], myValues[it]) })
        // Taken away elsewhere, and kept as the sheet showed them
        val again = shownValues.orEmpty().filterKeys { it !in draft.typed && values[it] != null && !same(values[it], newerValues[it]) }
        // As stored and not as shown, since a length in inches is rounded
        val boxes = if (again.isEmpty()) kept else
            MeasureDraft(typed = kept.typed.mapValues { typedValues[it.key]?.value?.content.orEmpty() } + again, kinds = draft.kinds)
        // The day that was shown, also when the entry gets another day than the one it was counted from
        val choice = bringBack?.let { BringBackChoice.of(wanted[COMES_BACK].string?.let(LocalDate::parse)) }
        val corrected = log.correctEntry(subjectId, from, words, LocalDate.parse(checkNotNull(wanted[DAY].string)), records,
            entries.keeps(row.key.id, boxes, measurements, kinds), subject, choice,
            (wanted[MENTIONS] as JsonArray).map { it.jsonObject })
            .map { if (it is RecordWrite.Edit && it.key == row.key) RecordWrite.Edit(it.key, turned + it.edits) else it }
        return corrected + entries.correct(row, corrected, boxes, measurements, kinds)
    }

    companion object {
        // The names the question about a newer version has them under
        const val TEXT = "text"
        const val MENTIONS = "mentions"
        const val DAY = "day"
        const val COMES_BACK = "comesBackOn"
        const val MEASUREMENTS = "measurements"
    }
}

/** An amount means nothing without its unit, as RecordGroups.CareLog has it in the web app. */
private val careShape = EditShape(groups = listOf(listOf("harvestAmount", "harvestUnit")))

/**
 * The correction of care put together with what was changed elsewhere while its sheet was open. [mine] and [newer] are the
 * entry with and without what was typed, and [opened] is it with what the sheet showed before that was typed.
 */
fun correctedCare(opened: PlantCareEntry, mine: PlantCareEntry, newer: PlantCareEntry, answers: EditAnswers): PlantCareEntry {
    val typed = mine.corrections()
    val wanted = careShape.merge(opened.corrections(), typed, newer.corrections(), answers)
    fun <T> pick(field: String, of: PlantCareEntry.() -> T) = (if (same(wanted[field], typed[field])) mine else newer).of()
    return mine.copy(
        occurredOn = pick("occurredOn") { occurredOn }, moisture = pick("moisture") { moisture },
        reservoirLevel = pick("reservoirLevel") { reservoirLevel }, waterLitres = pick("waterLitres") { waterLitres },
        ec = pick("ec") { ec }, ph = pick("ph") { ph }, harvestAmount = pick("harvestAmount") { harvestAmount },
        harvestUnit = pick("harvestUnit") { harvestUnit }, notes = pick("notes") { notes },
    )
}
