package app.stikling.core.today

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant
import app.stikling.core.storedRecord
import app.stikling.core.readAs

open class TimelineCorrectionsGoldenVectorsTest {
    /** Whether the stored records have their fields spelled another way. */
    protected open val respelled = false

    private val space = RecordSpace(RecordOwner.Collection, "synthetic-collection")
    private val all = wireJson.parseToJsonElement(goldenVectors("timeline-corrections")).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.rows(name: String, kind: String = name) = getValue(name).jsonArray.map { storedRecord(space, kind, it.toString(), respelled) }
    private fun entry(input: JsonObject) = storedRecord(space, "timeline", input.getValue("entry").toString(), respelled)
    private fun stored(input: JsonObject) = input.rows("photos") + input.rows("measurements") +
        storedRecord(space, "plants", input.getValue("plant").toString(), respelled)

    private fun writer(input: JsonObject, role: CollectionRole = CollectionRole.Editor, person: String = input.text("person")) = PlantLogWrites(
        WriteContext(space, Instant.parse(input.text("now")), UtcOffset(hours = 1).asTimeZone(), person) { error("No new record") }, role,
    )

    private fun run(input: JsonObject, writer: PlantLogWrites): List<RecordWrite> {
        val plant = input.getValue("plant").jsonObject.text("id")
        return if (input.text("action") == "delete") writer.deleteEntry(plant, entry(input), stored(input))
        else writer.correctEntry(plant, entry(input), input["text"]?.jsonPrimitive?.contentOrNull, LocalDate.parse(input.text("day")), stored(input))
    }

    @Test
    fun correctingAndDeletingSavesWhatTheWebSaves() {
        assertTrue(all.size >= 20)
        for (case in all) {
            val label = case.text("name")
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            if (expected.getValue("rejected").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(label) { run(input, writer(input)) }
                continue
            }
            val before = (stored(input) + entry(input)).associateBy { it.key }
            val after = run(input, writer(input)).map { before.getValue((it as RecordWrite.Edit).key).edit(it.edits) }
            for (kind in listOf("timeline", "photos", "measurements", "plants")) {
                val saved = after.filter { it.key.kind == kind }.map { it.data }
                assertEquals(expected.getValue(kind).jsonArray.toList(), saved.map { it.readAs(respelled) }, "$label $kind")
            }
        }
    }

    private fun case(name: String) = all.first { it.text("name") == name }.getValue("input").jsonObject

    @Test
    fun aHelperCorrectsAndDeletesOnlyTheirOwnNotesAndNeverMakesThemAPhoto() {
        // What a helper may change goes by the exact names, as the server checks them
        if (respelled) return
        val input = case("A note with a photo can be emptied and becomes a photo.")
        val edit = run(input, writer(input, CollectionRole.Helper)).single() as RecordWrite.Edit
        assertEquals(JsonPrimitive("Note"), entry(input).edit(edit.edits).data["kind"])

        val delete = case("Deleting a note takes its photos, the cover and its measurements with it.")
        val kinds = run(delete, writer(delete, CollectionRole.Helper)).map { (it as RecordWrite.Edit).key.kind }
        assertEquals(listOf("photos", "photos", "timeline"), kinds)

        val stranger = input.getValue("plant").jsonObject.text("id")
        for (other in listOf(input, delete)) {
            assertFailsWith<IllegalArgumentException> { run(other, writer(other, CollectionRole.Helper, stranger)) }
            assertFailsWith<IllegalArgumentException> { run(other, writer(other, CollectionRole.Viewer)) }
        }
    }

    @Test
    fun anEntryOfAnotherPlantIsRefused() {
        val input = case("Deleting a note writes a tombstone.")
        assertFailsWith<IllegalArgumentException> { writer(input).deleteEntry(input.text("person"), entry(input), emptyList()) }
    }
}

class RespelledTimelineCorrectionsGoldenVectorsTest : TimelineCorrectionsGoldenVectorsTest() {
    override val respelled = true
}
