package app.stikling.core.today

import app.stikling.core.care.CareKind
import app.stikling.core.care.CareLog
import app.stikling.core.goldenVectors
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.string
import app.stikling.core.sync.wireJson
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant
import app.stikling.core.storedRecord
import app.stikling.core.asTheWebReads

open class PlantCareWritesGoldenVectorsTest {
    /** Whether the stored records have their fields spelled another way. */
    protected open val respelled = false

    private val space = RecordSpace(RecordOwner.Collection, "synthetic-collection")
    private val zone = UtcOffset(hours = 1).asTimeZone()
    private val cases by lazy {
        wireJson.parseToJsonElement(goldenVectors("plant-care-actions")).jsonObject.getValue("cases").jsonArray
    }

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.ids(name: String) = getValue(name).jsonArray.map { it.jsonPrimitive.content }

    private fun stored(input: JsonObject) = input.getValue("stored").jsonObject.flatMap { (kind, rows) ->
        rows.jsonArray.map { storedRecord(space, kind, it.toString(), respelled) }
    }

    private fun run(input: JsonObject, rows: List<RawRecord>, role: CollectionRole): Pair<Int?, List<RecordWrite>> {
        val newIds = input.ids("newIds").iterator()
        val context = WriteContext(space, Instant.parse(input.text("now")), zone, input["person"].string) { newIds.next() }
        val writer = PlantCareWrites(context, role, rows)
        val fields = input.getValue("fields").jsonObject
        val day = LocalDate.parse(input.text("day"))
        val entry = PlantCareEntry.read(fields).copy(occurredOn = day)
        val ids = input.ids("ids")
        val writes = when (input.text("action")) {
            "log" -> fields["id"].string?.let { writer.log(it) } ?: writer.log(ids.single(), entry)
            "many" -> return writer.logMany(ids, entry).let { it.count to it.writes }
            "reservoir" -> writer.logReservoir(ids.single(), entry.reservoirLevel!!,
                input.getValue("danish").jsonPrimitive.boolean, day, entry.notes)
            "update" -> listOf(writer.update(ids.single(), entry))
            "mark" -> writer.markOuterPotEmptied(ids)
            "delete" -> writer.delete(ids.single())
            "undo" -> writer.undoWatering(ids.single())
            else -> error("Unknown care action.")
        }
        return null to writes
    }

    @Test
    fun eachActionMatchesTheServiceInWriteOrderIncludingNestedFields() {
        assertTrue(cases.size >= 79)
        for (case in cases.map { it.jsonObject }) {
            val label = case.text("name")
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            val rows = stored(input)
            val role = CollectionRole.valueOf(input.text("role"))
            // What a helper may change goes by the exact names, as the server checks them
            if (respelled && role == CollectionRole.Helper) continue
            if (expected.getValue("rejected").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(label) { run(input, rows, role) }
                continue
            }
            val (count, writes) = run(input, rows, role)
            assertEquals(expected["count"], JsonPrimitive(count), label)
            val actual = writes.map { write ->
                when (write) {
                    is RecordWrite.New -> write.record.also { row ->
                        assertTrue(rows.none { it.key == row.key }, label)
                    }
                    is RecordWrite.Edit -> rows.single { it.key == write.key }.edit(write.edits)
                }
            }
            assertTrue(actual.all { it.key.space == space }, label)
            val kinds = listOf("careLogs", "timeline", "plants", "putOffs")
            assertEquals(kinds.sumOf { expected.getValue(it).jsonArray.size }, actual.size, label)
            for (kind in kinds) {
                val wanted = expected.getValue(kind).jsonArray
                val saved = JsonArray(actual.filter { it.key.kind == kind }.map { it.data })
                if (respelled) {
                    assertEquals(wanted, saved.asTheWebReads(), label)
                    continue
                }
                // Compact JSON compares field order even inside doses and history arguments.
                assertEquals(wanted.toString(), saved.toString(), label)
            }
        }
    }

    @Test
    fun aUnitInAnotherLetterCaseIsKeptWhenOnlyTheNoteChanges() {
        val log = "abcdef00-1234-4567-89ab-000000000001"
        val row = RawRecord.read(space, "careLogs", """{"id":"$log","plantId":"abcdef00-1234-4567-89ab-000000000002",
            "occurredOn":"2026-12-01","kind":"Harvested","harvestAmount":2,"harvestUnit":"pieces",
            "createdAt":"2026-12-01T10:00:00+00:00","updatedAt":"2026-12-01T10:00:00+00:00"}""")
        val context = WriteContext(space, Instant.parse("2026-12-02T10:00:00Z"), zone, null) { error("Nothing is new.") }
        val writer = PlantCareWrites(context, CollectionRole.Editor, listOf(row))

        val edit = writer.update(log, PlantCareEntry(LocalDate(2026, 12, 1), CareKind.Harvested, harvestAmount = "2", notes = "Sweet"))

        val after = row.edit(edit.edits).data
        assertEquals(JsonPrimitive("pieces"), after["harvestUnit"])
        assertEquals(JsonPrimitive("Sweet"), after["notes"])
    }

    @Test
    fun aLogWithImportedNamesIsReadAndCorrectedAsTheWebReadsIt() {
        val log = "abcdef00-1234-4567-89ab-000000000001"
        val row = RawRecord.read(space, "careLogs", """{"id":"$log","PlantId":"abcdef00-1234-4567-89ab-000000000002",
            "OccurredOn":"2026-12-01","Kind":"MoistureReading","moisture":1,"Moisture":4,
            "createdAt":"2026-12-01T10:00:00+00:00","updatedAt":"2026-12-01T10:00:00+00:00"}""")
        val context = WriteContext(space, Instant.parse("2026-12-02T10:00:00Z"), zone, null) { error("Nothing is new.") }
        val writer = PlantCareWrites(context, CollectionRole.Editor, listOf(row))

        assertEquals(CareKind.MoistureReading, RecordReader(zone).decode<CareLog>(row.data)?.kind)

        val edit = writer.update(log, PlantCareEntry(LocalDate(2026, 12, 1), CareKind.MoistureReading, moisture = 6))
        val after = row.edit(edit.edits).data
        // The web takes the last spelling and sync the exact one
        assertEquals(JsonPrimitive(6), after["Moisture"])
        assertEquals(JsonPrimitive(6), after["moisture"])
        assertEquals(6, RecordReader(zone).decode<CareLog>(after)?.moisture)
    }

    @Test
    fun undoingAnImportedWateringTakesTheFeedingWithIt() {
        val plant = "abcdef00-1234-4567-89ab-000000000002"
        fun log(n: Int, fields: String) = RawRecord.read(space, "careLogs",
            """{"id":"abcdef00-1234-4567-89ab-00000000000$n","PlantId":"$plant","OccurredOn":"2026-12-01",
            "CreatedAt":"2026-12-01T10:00:00+00:00","UpdatedAt":"2026-12-01T10:00:00+00:00",$fields}""")
        val watering = log(3, """"Kind":"Watered"""")
        val feeding = log(4, """"Kind":"Fertilised","FeedId":"abcdef00-1234-4567-89ab-000000000005"""")
        val context = WriteContext(space, Instant.parse("2026-12-01T11:00:00Z"), zone, null) { error("Nothing is new.") }
        val writer = PlantCareWrites(context, CollectionRole.Editor, listOf(watering, feeding))

        val edits = writer.undoWatering(watering.key.id).filterIsInstance<RecordWrite.Edit>()

        assertEquals(setOf(watering.key, feeding.key), edits.map { it.key }.toSet())
        for (row in listOf(watering, feeding)) {
            val after = row.edit(edits.single { it.key == row.key }.edits).data
            assertNotNull(after["deletedAt"].string)
        }
    }

    @Test
    fun aLogWithNormalNamesIsNotCopiedToBeRead() {
        val data = RawRecord.read(space, "careLogs", """{"id":"abcdef00-1234-4567-89ab-000000000001","kind":"Watered",
            "products":[{"name":"Grow","amount":1}],"future":true}""").data

        assertSame(data, careLogFields(data))
    }

    @Test
    fun aViewerCannotPerformAnyCareAction() {
        val inputs = cases.map { it.jsonObject }.filterNot { it.getValue("expected").jsonObject.getValue("rejected").jsonPrimitive.boolean }
            .map { it.getValue("input").jsonObject }.distinctBy { it.text("action") }
        assertEquals(7, inputs.size)
        for (input in inputs) {
            assertFailsWith<IllegalArgumentException>(input.text("action")) { run(input, stored(input), CollectionRole.Viewer) }
        }
    }

    @Test
    fun aHelperCannotUseANewIdToReplaceSomeoneElsesEntry() {
        val input = cases.first().jsonObject.getValue("input").jsonObject
        val rows = stored(input)
        val old = rows.single { it.key.kind == "careLogs" }
        val context = WriteContext(space, Instant.parse(input.text("now")), zone, old.key.id) { old.key.id }
        val writer = PlantCareWrites(context, CollectionRole.Helper, rows)
        assertFailsWith<IllegalArgumentException> {
            writer.log(input.ids("ids").single(), PlantCareEntry(LocalDate.parse(input.text("day"))))
        }
    }

    @Test
    fun aSnapshotCannotContainAnotherCollectionsRecords() {
        val input = cases.first().jsonObject.getValue("input").jsonObject
        val plant = stored(input).first()
        val other = RecordSpace(RecordOwner.Collection, "other")
        assertFailsWith<IllegalArgumentException> {
            run(input, listOf(RawRecord.read(other, plant.key.kind, plant.json)), CollectionRole.Editor)
        }
    }
}

class RespelledPlantCareWritesGoldenVectorsTest : PlantCareWritesGoldenVectorsTest() {
    override val respelled = true
}
