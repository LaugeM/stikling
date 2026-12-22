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

class PlantLogWritesGoldenVectorsTest {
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
            val stored = RawRecord.read(space, "careLogs", input.getValue("stored").toString())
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
                    assertEquals(want, JsonArray(actual.map { it.first.data }), label)
                    actual.forEachIndexed { index, (row, fresh) ->
                        if (fresh) assertEquals(want[index].jsonObject.keys.toList(), row.data.keys.toList(), label)
                    }
                }
            }
        }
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
