package app.stikling.core.today

import app.stikling.core.care.SubjectType
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.string
import app.stikling.core.timeline.BringBack
import app.stikling.core.timeline.BringBackChoice
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class EntryCorrectionsTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val plant = "abcdef00-1234-4567-89ab-000000000001"
    private val entryId = "abcdef00-1234-4567-89ab-000000000040"
    private val day = LocalDate(2026, 12, 10)
    private var made = 0
    private val context = WriteContext(space, Instant.parse("2026-12-18T07:00:00Z"), TimeZone.UTC, null) {
        "abcdef00-1234-4567-89ab-0000000009" + (++made).toString().padStart(2, '0')
    }

    private fun entry(more: String) = RawRecord.read(space, "timeline",
        """{"id":"$entryId","subjectType":"Plant","subjectId":"$plant","occurredAt":"2026-12-10T10:00:00Z","photoIds":[],
            "updatedAt":"2026-12-11T10:00:00Z","deletedAt":null,"future":1,$more}""")
    private fun note(text: String, more: String = "") = entry(""""kind":"Note","text":"$text"$more""")
    private val emptied = entry(""""kind":"Change","event":"Measured","text":"Measured: 10 cm tall","lines":[{"key":"Measured","args":[]}]""")
    private fun height(value: String, more: String = "") = RawRecord.read(space, "measurements",
        """{"id":"abcdef00-1234-4567-89ab-000000000501","entryId":"$entryId","subjectType":"Plant","subjectId":"$plant","kind":"Height",
            "value":$value,"measuredAt":"2026-12-10T10:00:00Z","updatedAt":"2026-12-10T10:00:00Z","deletedAt":null,"future":2$more}""")
    private val typedHeight = MeasureDraft(typed = mapOf("Height" to "12"), before = mapOf("Height" to "10"))

    private fun correct(
        stored: RawRecord?, text: String?, was: NoteShown = NoteShown(), records: List<RawRecord> = emptyList(),
        bringBack: BringBackChoice? = null, measures: MeasureDraft = MeasureDraft(), opened: OpenedEntry? = null,
        answers: EditAnswers = EditAnswers(),
    ) = NoteCorrections(context, CollectionRole.Editor, danish = false)
        .correct(SubjectType.Plant, plant, stored, opened, text, day, bringBack, measures, was, records, emptyList(), answers)

    private fun asked(what: () -> Unit) = assertFailsWith<AskFirst> { what() }.question
    private fun applied(rows: List<RawRecord>, writes: List<RecordWrite>?): List<RawRecord> {
        val all = LinkedHashMap(rows.associateBy { it.key })
        for (write in checkNotNull(writes)) when (write) {
            is RecordWrite.New -> all[write.record.key] = write.record
            is RecordWrite.Edit -> all[write.key] = all.getValue(write.key).editToSave(write.edits)
        }
        return all.values.toList()
    }
    private fun List<RawRecord>.field(name: String) = single { it.key.kind == "timeline" }.data[name].string
    private fun List<RawRecord>.heights() =
        MeasurementForm.byEntry(this, TimeZone.UTC, false)[entryId].orEmpty().map { "${it.key} ${it.value.content}" }

    @Test
    fun whatWasOnlyChangedElsewhereIsKept() {
        val now = note("New leaf", ""","comesBackOn":"2027-03-01"""")
        val after = applied(listOf(now), correct(now, "Two leaves", NoteShown("New leaf", bringBack = BringBackChoice()),
            bringBack = BringBackChoice.of(LocalDate(2027, 3, 1))))
        assertEquals(listOf("Two leaves", "2027-03-01"), listOf("text", "comesBackOn").map { after.field(it) })
    }

    @Test
    fun aMeasurementChangedInBothIsAskedAbout() {
        val rows = listOf(note("New leaf"), height("11"))
        val question = asked { correct(rows[0], "New leaf", records = rows.drop(1), measures = typedHeight) } as EditQuestion.Newer
        assertEquals("measurements/Height", question.conflicts.single().unit.name)

        fun heights(choice: EditChoice) = applied(rows, correct(rows[0], "New leaf", records = rows.drop(1), measures = typedHeight,
            answers = EditAnswers().pick(question.conflicts.single(), choice))).heights()
        assertEquals(listOf("Height 12"), heights(EditChoice.Mine))
        assertEquals(listOf("Height 11"), heights(EditChoice.Newer))
    }

    @Test
    fun aNoteWhoseTextWasTakenOutElsewhereIsANoteAgainWithTheTextThatIsKept() {
        val rows = listOf(emptied, height("10"))
        val question = asked { correct(emptied, "Two leaves", NoteShown("New leaf"), rows.drop(1)) } as EditQuestion.Newer
        val after = applied(rows, correct(emptied, "Two leaves", NoteShown("New leaf"), rows.drop(1),
            answers = EditAnswers().pick(question.conflicts.single(), EditChoice.Mine)))
        assertEquals(listOf("Note", "Two leaves", null), listOf("kind", "text", "event").map { after.field(it) })
        assertEquals(listOf("Height 10"), after.heights())
    }

    @Test
    fun aDayToComeBackIsNotLostWithTheTextThatWasTakenOutElsewhere() {
        val rows = listOf(emptied, height("10"))
        fun save(answers: EditAnswers = EditAnswers()) = correct(emptied, null,
            NoteShown(bringBack = BringBackChoice(), textWithBringBack = "New leaf"), rows.drop(1),
            bringBack = BringBackChoice(BringBack.OnADay, LocalDate(2027, 3, 1)), answers = answers)
        val question = asked { save() } as EditQuestion.Newer
        assertEquals(listOf<Any>(NoteReason.NeedsTextToComeBack), question.reasons)
        val text = question.conflicts.single()
        assertEquals("text", text.unit.name)

        val after = applied(rows, save(EditAnswers().pick(text, EditChoice.Mine)))
        assertEquals(listOf("Note", "New leaf", "2027-03-01"), listOf("kind", "text", "comesBackOn").map { after.field(it) })
        // Without the text there is still nothing to come back with
        assertEquals(question.reasons, (asked { save(EditAnswers().pick(text, EditChoice.Newer)) } as EditQuestion.Newer).reasons)
    }

    @Test
    fun aDeletedNoteComesBackWithItsMeasurements() {
        val opened = OpenedEntry.of(note("New leaf"), listOf(height("10")))
        // Sync leaves only the dates of a deleted record
        fun gone(row: RawRecord) = RawRecord.read(space, row.key.kind,
            """{"id":"${row.key.id}","updatedAt":"2026-12-17T10:00:00Z","deletedAt":"2026-12-17T10:00:00Z"}""")
        val rows = listOf(gone(opened.row), gone(opened.measurements.single()))
        fun save(answers: EditAnswers) = correct(rows[0], "Two leaves", NoteShown("New leaf"), rows.drop(1), opened = opened, answers = answers)
        assertEquals(EditQuestion.Deleted, asked { save(EditAnswers()) })

        val after = applied(rows, save(EditAnswers(bringBack = true)))
        assertEquals(listOf("Two leaves", "1", null), listOf("text", "future", "deletedAt").map { name ->
            after.first { it.key.kind == "timeline" }.data[name].let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content.takeIf { it != "null" } }
        })
        assertEquals(listOf("Height 10"), after.heights())
        assertTrue(after.all { it.data["updatedAt"].string!! > "2026-12-17T10:00:00Z" })
    }

    @Test
    fun anEntryOfPhotosHasNothingToComeBackWith() {
        val opened = OpenedEntry(entry(""""kind":"Photo","text":null"""))
        assertNull(correct(null, null, opened = opened))
    }

    @Test
    fun careKeepsWhatWasChangedElsewhereAndAsksAboutTheSameField() {
        val opened = PlantCareEntry(day, notes = "Rain", waterLitres = "1")
        val newer = opened.copy(waterLitres = "2.0", notes = "Filtered")
        assertEquals("2.0", correctedCare(newer.copy(notes = "Rain"), newer.copy(notes = "Filtered"), newer, EditAnswers()).waterLitres)

        val was = newer.copy(notes = "Rain")
        val mine = newer.copy(notes = "Tap water")
        val question = asked { correctedCare(was, mine, newer, EditAnswers()) } as EditQuestion.Newer
        fun notes(choice: EditChoice) = correctedCare(was, mine, newer, EditAnswers().pick(question.conflicts.single(), choice)).notes
        assertEquals(listOf<String?>("Tap water", "Filtered"), EditChoice.entries.map(::notes))
    }
}
