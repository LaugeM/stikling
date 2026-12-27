package app.stikling.core.today

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant
import app.stikling.core.storedRecord
import app.stikling.core.readAs

open class PlantLogWritesGoldenVectorsTest {
    /** Whether the stored records have their fields spelled another way. */
    protected open val respelled = false

    private val space = RecordSpace(RecordOwner.Collection, "synthetic-collection")
    private val zone = UtcOffset(hours = 1).asTimeZone()
    private val all get() = wireJson.parseToJsonElement(goldenVectors("plant-log-writes")).jsonObject.getValue("cases").jsonArray
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.optional(name: String) = this[name]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.strings(name: String) = getValue(name).jsonArray.map { it.jsonPrimitive.content }
    private fun moment(text: String): PlantLogMoment = PlantLogMoment(Instant.parse(text),
        if (text.endsWith("Z")) UtcOffset.ZERO else UtcOffset.parse(text.takeLast(6)))
    private fun context(input: JsonObject): WriteContext {
        val ids = input.strings("ids").iterator()
        return WriteContext(space, Instant.parse(input.text("now")), zone, input.optional("person")) { ids.next() }
    }

    @Test
    fun eachActionMatchesTheRecordsSavedByTheWebServices() {
        assertTrue(all.size >= 18)
        for (case in all.map { it.jsonObject }) {
            val label = case.text("name")
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            val stored = storedRecord(space, "careLogs", input.getValue("stored").toString(), respelled)
            val plants = input.strings("plants")
            val notes = input.optional("text")
            val day = LocalDate.parse(input.text("day"))
            val reading = input.getValue("reading").jsonPrimitive.int
            val writer = PlantLogWrites(context(input), CollectionRole.Editor)
            val action = {
                when (input.text("action")) {
                    "note" -> writer.addNote(plants, notes!!, input.optional("at")?.let(::moment))
                    "photos" -> writer.addPhotos(plants.first(), input.getValue("photos").jsonArray.map {
                        val row = it.jsonObject
                        PlantLogPhoto(row.text("id"), moment(row.text("takenAt")))
                    }, notes, input.getValue("asNotes").jsonPrimitive.boolean)
                    "createReading" -> listOf(writer.createReading(plants.first(), day, reading, notes))
                    "correctReading" -> listOf(writer.correctReading(plants.first(), stored, day, reading, notes))
                    "delete" -> writer.deleteCare(plants.first(), stored)
                    else -> error(label)
                }
            }
            if (expected.getValue("rejected").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(label) { action() }
            } else {
                val rows = action().map { write -> when (write) {
                    is RecordWrite.New -> write.record to true
                    is RecordWrite.Edit -> { assertEquals(stored.key, write.key, label); stored.edit(write.edits) to false }
                }}
                for (kind in listOf("timeline","careLogs")) {
                    val want = expected.getValue(kind).jsonArray
                    val actual = rows.filter { it.first.key.kind == kind }
                    assertEquals(want, JsonArray(actual.map { it.first.data }).readAs(respelled), label)
                    actual.forEachIndexed { index, (row, fresh) ->
                        if (fresh && !respelled) assertEquals(want[index].jsonObject.keys.toList(), row.data.keys.toList(), label)
                    }
                }
            }
        }
    }

    @Test
    fun aReadingKindInAnotherLetterCaseCanBeCorrected() {
        val plant = "abcdef00-1234-4567-89ab-000000000001"
        val stored = RawRecord.read(space, "careLogs", """{"id":"abcdef00-1234-4567-89ab-000000000203",
            "plantId":"$plant","kind":"moisturereading","moisture":2,"occurredOn":"2026-01-14",
            "createdAt":"2026-01-14T09:00:00+00:00","updatedAt":"2026-01-14T09:00:00+00:00","deletedAt":null}""")
        val writer = PlantLogWrites(WriteContext(space, Instant.parse("2026-01-15T09:00:00Z"), zone, null) {
            "abcdef00-1234-4567-89ab-000000000101"
        }, CollectionRole.Editor)
        val edit = writer.correctReading(plant, stored, LocalDate(2026, 1, 15), 7, "again")
        val after = stored.edit(edit.edits).data
        assertEquals(JsonPrimitive(7), after["moisture"])
        assertEquals(JsonPrimitive("2026-01-15"), after["occurredOn"])
    }

    private val imported = "abcdef00-1234-4567-89ab-000000000002"
    private fun editor() = PlantLogWrites(
        WriteContext(space, Instant.parse("2026-01-15T12:00:00Z"), zone, null) { error("Nothing is new.") },
        CollectionRole.Editor,
    )

    @Test
    fun anImportedReadingIsCorrectedAndDeletedInEverySpelling() {
        val stored = RawRecord.read(space, "careLogs", """{"id":"abcdef00-1234-4567-89ab-000000000001",
            "PlantId":"$imported","OccurredOn":"2026-01-14","Kind":"MoistureReading","Moisture":1,
            "CreatedAt":"2026-01-14T09:00:00+00:00","UpdatedAt":"2026-01-14T09:00:00+00:00"}""")

        val corrected = stored.edit(editor().correctReading(imported, stored, LocalDate(2026, 1, 15), 6, null).edits).data
        val deleted = stored.edit((editor().deleteCare(imported, stored).single() as RecordWrite.Edit).edits).data

        assertEquals(JsonPrimitive(6), corrected["Moisture"])
        assertEquals(JsonPrimitive(6), corrected["moisture"])
        assertEquals(corrected["updatedAt"], corrected["UpdatedAt"])
        assertEquals(deleted["updatedAt"], deleted["deletedAt"])
    }

    @Test
    fun anImportedNoteIsCorrectedInTheSpellingThatIsShown() {
        val note = RawRecord.read(space, "timeline", """{"id":"abcdef00-1234-4567-89ab-000000000003",
            "SubjectId":"$imported","Kind":"Note","Text":"Old","OccurredAt":"2026-01-14T09:00:00+00:00",
            "UpdatedAt":"2026-01-14T09:00:00+00:00"}""")

        val edit = editor().correctEntry(imported, note, "New", LocalDate(2026, 1, 14), emptyList())
            .filterIsInstance<RecordWrite.Edit>().single()
        val after = note.edit(edit.edits).data

        assertEquals(JsonPrimitive("New"), after["Text"])
        assertEquals(JsonPrimitive("New"), after["text"])
    }

    @Test
    fun anOffsetLessStampIsReadInTheContextZone() {
        // Copenhagen is an hour ahead of UTC in January, so the stored text reads as 09:00 there.
        // The clock is two minutes before the UTC reading, so it is less than a day behind, and without
        // the zone the stamp would advance one tick past 10:00 instead of taking the clock.
        val plant = "abcdef00-1234-4567-89ab-000000000001"
        val stored = RawRecord.read(space, "careLogs", """{"id":"abcdef00-1234-4567-89ab-000000000203",
            "plantId":"$plant","kind":"Watered","occurredOn":"2026-01-14",
            "createdAt":"2026-01-14T09:00:00+00:00","updatedAt":"2026-01-15T10:00:00","deletedAt":null}""")
        val copenhagen = WriteContext(space, Instant.parse("2026-01-15T09:58:00Z"), TimeZone.of("+01:00"), null) {
            "abcdef00-1234-4567-89ab-000000000101"
        }
        val writer = PlantLogWrites(copenhagen, CollectionRole.Editor)
        val edit = writer.deleteCare(plant, stored).single() as RecordWrite.Edit
        val after = stored.edit(edit.edits).data
        assertEquals(JsonPrimitive("2026-01-15T09:58:00+00:00"), after["updatedAt"])
        assertEquals(after["updatedAt"], after["deletedAt"])
    }

    @Test
    fun onlyAnEditorOrTheHelperWhoAddedTheEntryMayCorrectOrDeleteIt() {
        val input = all[0].jsonObject.getValue("input").jsonObject
        val ctx = context(input)
        val plant = input.strings("plants").first()
        val raw = input.getValue("stored").jsonObject
        val unknown = buildJsonObject { put("later", JsonArray(listOf(JsonPrimitive(7)))) }
        fun row(values: JsonObject, where: RecordSpace = space) = RawRecord.read(where, "careLogs", values.toString())
        val original = row(JsonObject(raw + ("newField" to unknown)))
        val helper = PlantLogWrites(ctx, CollectionRole.Helper)
        val day = LocalDate.parse(input.text("day"))
        val edited = original.edit(helper.correctReading(plant, original, day, 3, "new").edits)
        val deleted = original.edit((helper.deleteCare(plant, original).single() as RecordWrite.Edit).edits)
        assertEquals(unknown, edited.data["newField"])
        assertEquals(unknown, deleted.data["newField"])
        val foreign = row(JsonObject(raw + ("createdBy" to JsonPrimitive(input.strings("plants").last()))))
        assertFailsWith<IllegalArgumentException> { helper.deleteCare(plant, foreign) }
        assertFailsWith<IllegalArgumentException> { helper.correctReading(plant, foreign, day, 5, null) }
        val other = RecordSpace(RecordOwner.Collection, "other")
        assertFailsWith<IllegalArgumentException> { helper.deleteCare(plant, row(raw, other)) }
        assertFailsWith<IllegalArgumentException> { helper.deleteCare(input.strings("plants").last(), original) }
        val viewer = PlantLogWrites(ctx, CollectionRole.Viewer)
        assertFailsWith<IllegalArgumentException> { viewer.addNote(listOf(plant), "x") }
        assertFailsWith<IllegalArgumentException> { viewer.addPhotos(plant, emptyList()) }
        assertFailsWith<IllegalArgumentException> { viewer.createReading(plant, day, 3, "x") }
        assertFailsWith<IllegalArgumentException> { viewer.deleteCare(plant, original) }
        assertFailsWith<IllegalArgumentException> { viewer.correctReading(plant, original, day, 3, null) }
        val attach = helper.addPhotos(plant, listOf(PlantLogPhoto(plant, PlantLogMoment(ctx.now))))
        assertEquals(JsonPrimitive("Note"), (attach.single() as RecordWrite.New).record.data["kind"])
    }
}

class RespelledPlantLogWritesGoldenVectorsTest : PlantLogWritesGoldenVectorsTest() {
    override val respelled = true
}
