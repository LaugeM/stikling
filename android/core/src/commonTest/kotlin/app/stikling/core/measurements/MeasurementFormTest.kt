package app.stikling.core.measurements

import app.stikling.core.care.SubjectType
import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.PlantLogWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class MeasurementFormTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val plant = "abcdef00-1234-4567-89ab-000000000001"
    private val entryId = "abcdef00-1234-4567-89ab-000000000040"
    private val corm = "abcdef00-1234-4567-89ab-000000000060"
    private fun vectors() = wireJson.parseToJsonElement(goldenVectors("measurement-forms")).jsonObject["cases"]!!.jsonArray
        .map { it.jsonObject }
    private fun JsonObject.s(name: String) = getValue(name).jsonPrimitive.content

    private var made = 0
    private fun context() = WriteContext(space, Instant.parse("2026-12-18T07:00:00Z"), TimeZone.UTC, null) {
        "abcdef00-1234-4567-89ab-0000000009" + (++made).toString().padStart(2, '0')
    }

    private val height = MeasureField(MeasureKind.Height, null, null, true)
    private val leaves = MeasureField(MeasureKind.Leaves, null, null, false)
    private fun typed(vararg boxes: Pair<MeasureField, String>, inches: Boolean = false, danish: Boolean = false) =
        boxes.fold(MeasureDraft()) { draft, (field, text) -> MeasurementForm.type(field, text, emptyList(), draft, inches, danish) }

    private fun measurement(id: Int, kind: String, value: String, updated: String = "2026-12-10T10:00:00Z") = RawRecord.read(
        space, "measurements",
        """{"id":"abcdef00-1234-4567-89ab-00000000050$id","entryId":"$entryId","subjectType":"Plant","subjectId":"$plant",
            "kind":"$kind","value":$value,"measuredAt":"2026-12-10T10:00:00Z","updatedAt":"$updated","deletedAt":null,"future":true}""",
    )

    private val cormKind = RawRecord.read(space, "ownMeasureKinds", """{"id":"$corm","name":"Corm size","isLength":true}""")
    private val measured = RawRecord.read(space, "timeline",
        """{"id":"$entryId","subjectType":"Plant","subjectId":"$plant","kind":"Change","event":"Measured",
            "occurredAt":"2026-12-10T10:00:00Z","photoIds":[],"deletedAt":null}""")

    private fun stored(rows: List<RawRecord>) = MeasurementForm.byEntry(rows, TimeZone.UTC, false)[entryId].orEmpty()

    private fun applied(rows: List<RawRecord>, writes: List<RecordWrite>): List<RawRecord> {
        val all = LinkedHashMap(rows.associateBy { it.key })
        for (write in writes) when (write) {
            is RecordWrite.New -> all[write.record.key] = write.record
            is RecordWrite.Edit -> all[write.key]?.let { all[write.key] = it.edit(write.edits) }
        }
        return all.values.toList()
    }

    private fun values(rows: List<RawRecord>) = stored(MeasurementForm.readable(rows)).associate { it.key to it.value.content }

    @Test
    fun theNumbersInTheBoxesAreTheWebs() {
        val cases = vectors().map { it to it.getValue("input").jsonObject }.filter { it.second.s("action") != "emptied" }
        assertTrue(cases.size >= 20)
        for ((case, input) in cases) {
            val inches = input.getValue("inches").jsonPrimitive.boolean
            if (input.s("action") == "shown") {
                assertEquals(case.s("expected"),
                    MeasurementForm.shown(true, input.getValue("value").jsonPrimitive, inches, false), case.s("name"))
            } else {
                val read = MeasurementForm.read(emptyList(), emptyList(), typed(height to input.s("text"), inches = inches))
                assertEquals(case.s("expected").toDouble(), read.values.single().value.content.toDouble(), case.s("name"))
            }
        }
    }

    @Test
    fun aNoteEmptiedOfItsTextStaysAsAnEntryOfItsMeasurementsAsOnTheWeb() {
        val cases = vectors().filter { it.getValue("input").jsonObject.s("action") == "emptied" }
        assertEquals(2, cases.size)
        for (case in cases) {
            val input = case.getValue("input").jsonObject
            val entry = RawRecord.read(space, "timeline", input.getValue("entry").toString())
            val c = WriteContext(space, Instant.parse(input.s("now")), UtcOffset(hours = 1).asTimeZone(), input.s("person")) { error("No id is needed.") }
            val writes = PlantLogWrites(c, CollectionRole.Editor)
                .correctEntry(plant, entry, " ", LocalDate.parse(input.s("day")), emptyList(), keepsMeasurements = true)
            val write = writes.single() as RecordWrite.Edit
            assertEquals(case.getValue("expected").jsonArray.single(), entry.edit(write.edits).data, case.s("name"))
        }
    }

    @Test
    fun bothDecimalSignsAreReadAndAWrongNumberIsToldApart() {
        assertEquals("12.5", MeasurementForm.read(emptyList(), emptyList(), typed(height to "12,5", danish = true)).values.single().value.content)
        assertEquals("12.5", MeasurementForm.read(emptyList(), emptyList(), typed(height to "12.5")).values.single().value.content)
        fun error(field: MeasureField, text: String) =
            MeasurementForm.read(emptyList(), emptyList(), typed(field to text)).errors[field.key]
        assertEquals(MeasureError.NotANumber, error(height, "tall"))
        assertEquals(MeasureError.Negative, error(height, "-1"))
        assertEquals(MeasureError.NotWhole, error(leaves, "2.5"))
    }

    @Test
    fun onlyTheBoxThatWasTouchedChangesAndTheOthersKeepWhatIsStoredNow() {
        val before = listOf(measurement(1, "Height", "10"), measurement(2, "Width", "5"))
        val draft = MeasurementForm.type(height, "12", stored(before), MeasureDraft(), false, false)
        // Another device saves another width while the sheet is open
        val now = listOf(before[0], measurement(2, "Width", "8", "2026-12-17T10:00:00Z"))

        val writes = MeasurementEntries(context(), CollectionRole.Editor, false).correct(measured, emptyList(), draft, now, emptyList())

        assertEquals(mapOf("Height" to "12", "Width" to "8"), values(applied(now, writes)))
        assertTrue(writes.all { it !is RecordWrite.Edit || it.key != now[1].key })
    }

    @Test
    fun aValueThatWasNotTouchedKeepsItsDecimals() {
        val before = listOf(measurement(1, "Height", "12.345"), measurement(2, "Width", "5"))
        val draft = MeasurementForm.type(MeasureField(MeasureKind.Width, null, null, true), "8", stored(before), MeasureDraft(), false, false)

        val writes = MeasurementEntries(context(), CollectionRole.Editor, false).correct(measured, emptyList(), draft, before, emptyList())

        assertEquals(mapOf("Height" to "12.345", "Width" to "8"), values(applied(before, writes)))
        assertTrue(writes.all { it !is RecordWrite.Edit || it.key != before[0].key })
    }

    @Test
    fun movingTheDayDoesNotLetTheOlderOfTwoValuesWin() {
        val before = listOf(measurement(1, "Height", "10"), measurement(2, "Height", "15", "2026-12-11T10:00:00Z"))
        val c = context()
        val corrected = PlantLogWrites(c, CollectionRole.Editor)
            .correctEntry(plant, measured, null, LocalDate(2026, 12, 8), before)
        val draft = MeasurementForm.type(leaves, "3", stored(before), MeasureDraft(), false, false)

        val writes = MeasurementEntries(c, CollectionRole.Editor, false).correct(measured, corrected, draft, before, emptyList())

        assertEquals(mapOf("Height" to "15", "Leaves" to "3"), values(applied(before, corrected + writes)))
    }

    @Test
    fun aBoxTypedBackToWhatItFirstShowedFollowsANewerValue() {
        val opened = stored(listOf(measurement(1, "Height", "10")))
        val now = stored(listOf(measurement(1, "Height", "15")))
        val changed = MeasurementForm.type(height, "11", opened, MeasureDraft(), false, false)

        val back = MeasurementForm.type(height, "10", now, changed, false, false)

        assertFalse(back.isChanged)
        assertEquals("15", MeasurementForm.text(height, now, back, false, false))
        assertEquals("15", MeasurementForm.read(emptyList(), now, back).values.single().value.content)
    }

    @Test
    fun theOtherBoxesKeepTheUnitSomethingWasTypedIn() {
        val boxes = stored(listOf(measurement(1, "Height", "25.4")))
        val draft = MeasurementForm.type(leaves, "3", boxes, MeasureDraft(), true, false)

        assertEquals("10", MeasurementForm.text(height, boxes, draft, false, false))
    }

    @Test
    fun zerosAfterTheDecimalsDoNotKeepALengthInCentimetres() {
        assertEquals("10", MeasurementForm.shown(true, JsonPrimitive("25.40000000000"), true, false))
    }

    @Test
    fun aCommaOrAPointIsTheDecimalSignAndThereAreNoThousands() {
        for (danish in listOf(false, true)) {
            fun read(field: MeasureField, text: String) =
                MeasurementForm.read(emptyList(), emptyList(), typed(field to text, danish = danish))
            for ((text, value) in listOf("12,5" to "12.5", "12.5" to "12.5", "1.250" to "1.3", "1,250" to "1.3")) {
                assertEquals(value, read(height, text).values.single().value.content, text)
            }
            assertEquals(MeasureError.NotANumber, read(height, "1.250,5").errors[height.key])
            assertEquals(MeasureError.NotWhole, read(leaves, "1,5").errors[leaves.key])
        }
    }

    @Test
    fun aCorrectionAddsAndRemovesMeasurements() {
        val before = listOf(measurement(1, "Height", "10"))
        val boxes = stored(before)
        var draft = MeasurementForm.type(height, "", boxes, MeasureDraft(), false, false)
        draft = MeasurementForm.type(leaves, "7", boxes, draft, false, false)

        val writes = MeasurementEntries(context(), CollectionRole.Editor, false).correct(measured, emptyList(), draft, before, emptyList())

        assertEquals(mapOf("Leaves" to "7"), values(applied(before, writes)))
    }

    @Test
    fun typingWhatIsStoredLeavesTheBoxUntouched() {
        val boxes = stored(listOf(measurement(1, "Height", "10")))
        val changed = MeasurementForm.type(height, "11", boxes, MeasureDraft(), false, false)
        assertFalse(MeasurementForm.type(height, "10", boxes, changed, false, false).isChanged)
        assertEquals(emptyList(), MeasurementEntries(context(), CollectionRole.Editor, false)
            .correct(measured, emptyList(), MeasureDraft(), listOf(measurement(1, "Height", "10")), emptyList()))
    }

    @Test
    fun aKindOfYourOwnThatWasRemovedKeepsItsBoxAndSaysSo() {
        val field = MeasureField(null, corm, "Corm size", true)
        val draft = MeasurementForm.type(field, "3", emptyList(), MeasureDraft(), false, false)
        assertTrue(MeasurementForm.fields(emptyList(), emptyList(), draft).any { it.ownKindId == corm })
        assertEquals(MeasureError.KindGone, MeasurementForm.read(emptyList(), emptyList(), draft).errors[corm])
        val kinds = MeasurementForm.ownKinds(listOf(cormKind), false)
        assertEquals(emptyMap(), MeasurementForm.read(kinds, emptyList(), draft).errors)
    }

    @Test
    fun theNewestValueOfAKindIsTheOneShown() {
        val rows = listOf(measurement(1, "Height", "10"), measurement(2, "Height", "11", "2026-12-11T10:00:00Z"))
        assertEquals(listOf("11"), stored(rows).map { it.value.content })
    }

    @Test
    fun aNoteAndItsMeasurementsAreOneListOfWritesAndAloneTheyAreAnEntry() {
        val note = RecordWrite.New(RawRecord.read(space, "timeline",
            """{"id":"$entryId","subjectType":"Plant","subjectId":"$plant","kind":"Note","text":"Hello",
                "occurredAt":"2026-12-18T07:00:00Z","photoIds":[],"deletedAt":null}"""))
        val entries = MeasurementEntries(context(), CollectionRole.Editor, false)

        val both = entries.withNote(note, typed(height to "12"), emptyList())
        assertEquals(listOf("timeline", "measurements"), both.map { (it as RecordWrite.New).record.key.kind })
        assertEquals(listOf<RecordWrite>(note), entries.withNote(note, MeasureDraft(), emptyList()))

        val alone = entries.alone(SubjectType.Plant, plant, typed(height to "12"), emptyList(), LocalDate(2026, 12, 18))
        val entry = (alone.first() as RecordWrite.New).record.data
        assertEquals("Measured", entry.getValue("event").jsonPrimitive.content)
        assertEquals(2, alone.size)
    }

    @Test
    fun aHelperMeasuresNothing() {
        val entries = MeasurementEntries(context(), CollectionRole.Helper, false)
        assertFailsWith<IllegalArgumentException> {
            entries.alone(SubjectType.Plant, plant, typed(height to "12"), emptyList(), LocalDate(2026, 12, 18))
        }
        assertEquals(emptyList(), entries.correct(measured, emptyList(), typed(height to "12"), emptyList(), emptyList()))
    }
}
