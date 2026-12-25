package app.stikling.core.fields

import app.stikling.core.storage.webField
import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant
import app.stikling.core.storedRecord
import app.stikling.core.readAs

open class OwnFieldWritesTest {
    /** Whether the stored records have their fields spelled another way. */
    protected open val respelled = false

    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val id = "abcdef00-1234-4567-89ab-000000000101"
    private val plantId = "abcdef00-1234-4567-89ab-000000000201"
    private val spare = "abcdef00-1234-4567-89ab-000000000999"
    private fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.contentOrNull
    private fun context() = WriteContext(space, Instant.parse("2026-03-01T10:00:00Z"), TimeZone.UTC, null) { spare }
    private fun row(kind: String, data: JsonObject) = storedRecord(space, kind, data.toString(), respelled)

    @Test
    fun aBulkEditKeepsOtherValuesUnderTheImportedSpelling() {
        val field = row("ownFields", buildJsonObject { put("id", id); put("name", "Colour") })
        val plant = row("plants", buildJsonObject {
            put("id", plantId)
            put("nickname", "Leaf")
            put("OwnFields", buildJsonObject { put(spare, "Keep") })
        })
        val service = OwnFieldWrites(listOf(field), listOf(plant), context(), CollectionRole.Editor)
        val write = assertIs<RecordWrite.Edit>(service.setValue(id, listOf(plantId), "Blue").writes.single())
        val saved = plant.editToSave(write.edits).data
        assertEquals(buildJsonObject { put(spare, "Keep"); put(id, "Blue") }, saved.webField("ownFields"))
    }

    @Test
    fun eachActionMatchesTheRecordsWrittenByTheService() {
        val vectors = wireJson.parseToJsonElement(goldenVectors("own-field-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(vectors.size >= 84)
        for (case in vectors.map { it.jsonObject }) {
            val name = case.text("name")!!
            val input = case.getValue("input").jsonObject
            val exp = case.getValue("expected").jsonObject
            val fields = input.getValue("fields").jsonArray.map { row("ownFields", it.jsonObject) }
            val plants = input.getValue("plants").jsonArray.map { row("plants", it.jsonObject) }
            val byKey = (fields + plants).associateBy { it.key }
            val ctx = WriteContext(space, Instant.parse(input.text("now")!!), TimeZone.UTC, input.text("personId")) { fail("Unexpected id: " + name) }
            val service = OwnFieldWrites(fields, plants, ctx, enumValueOf(input.text("role")!!), input.text("culture") == "da-DK")
            val field = input.text("fieldId")!!
            val value = input.text("value")
            val kind = FieldKind.valueOf(input.text("kind")!!)
            val flag = input.getValue("flag").jsonPrimitive.boolean
            val from = input.text("from")
            val choices = (input["choices"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
            val selected = input.getValue("selected").jsonArray.map { it.jsonPrimitive.content }

            fun run(): Pair<List<RecordWrite>, JsonElement> = when (input.text("action")) {
                "add" -> service.add(value!!, kind, choices, flag, flag).let { it.writes to JsonPrimitive(it.id) }
                "rename" -> service.rename(field, value!!) to JsonNull
                "kind" -> service.setKind(field, kind) to JsonNull
                "link" -> service.setLink(field, flag) to JsonNull
                "several" -> service.setSeveralPicks(field, flag) to JsonNull
                "addChoice" -> service.addChoice(field, value!!) to JsonNull
                "removeChoice" -> service.removeChoice(field, value!!) to JsonNull
                "renameChoice" -> service.renameChoice(field, from!!, value!!).let { it.writes to JsonPrimitive(it.count) }
                "remove" -> service.remove(field) to JsonNull
                "value" -> service.setValue(field, selected, value).let { it.writes to JsonPrimitive(it.count) }
                else -> fail("Unknown action: " + name)
            }
            if (exp.getValue("refused").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(name) { run() }
                continue
            }
            val (writes, result) = run()
            assertEquals(exp.getValue("result"), result, name)
            val expected = exp.getValue("writes").jsonArray
            assertEquals(expected.size, writes.size, name)
            writes.forEachIndexed { index, write ->
                val after = when (write) {
                    is RecordWrite.New -> write.record
                    is RecordWrite.Edit -> byKey.getValue(write.key).edit(write.edits)
                }
                val record = expected[index].jsonObject
                assertEquals(record.text("kind"), after.key.kind, name)
                val data = record.getValue("record").jsonObject
                assertEquals(data, after.data.readAs(respelled), name)
                if (write is RecordWrite.New && !respelled) assertEquals(data.keys.toList(), after.data.keys.toList(), name)
            }
        }
    }

    @Test
    fun addingANameHeldByARenamedFieldGetsAnIndependentId() {
        val holder = row("ownFields", buildJsonObject { put("id", fieldId("Leaf")); put("name", "Stem"); put("future", true) })
        val result = OwnFieldWrites(listOf(holder), emptyList(), context(), CollectionRole.Editor).add(" Leaf ", FieldKind.Text)
        assertEquals(spare, result.id)
        assertEquals(spare, (result.writes.single() as RecordWrite.New).record.key.id)
        assertEquals(JsonPrimitive("Stem"), (holder.data.readAs(respelled) as JsonObject)["name"])
    }

    @Test
    fun aRelevantUnreadableValueIsRefusedInsteadOfBeingErased() {
        val field = row("ownFields", buildJsonObject { put("id", id); put("name", "Colour") })
        val plant = row("plants", buildJsonObject { put("id", plantId); put("nickname", "Leaf"); put("ownFields", true) })
        val service = OwnFieldWrites(listOf(field), listOf(plant), context(), CollectionRole.Editor)
        assertFailsWith<IllegalArgumentException> { service.setValue(id, listOf(plantId), "Blue") }
        assertFailsWith<IllegalArgumentException> { service.renameChoice(id, "Blue", "Green") }
        assertTrue(service.setValue(id, listOf(spare), "Blue").writes.isEmpty())
    }

    @Test
    fun aLocalTimestampAheadOfTheClockKeepsItsOffsetWhenAdvancedOneTick() {
        val field = row("ownFields", buildJsonObject {
            put("id", id); put("name", "Stem"); put("updatedAt", "2026-03-01T11:00:20+01:00")
        })
        val write = OwnFieldWrites(listOf(field), emptyList(), context(), CollectionRole.Editor)
            .rename(id, "New name").single() as RecordWrite.Edit
        assertEquals(JsonPrimitive("2026-03-01T11:00:20.0000001+01:00"), field.edit(write.edits).data["updatedAt"])
    }

    @Test
    fun anUnreadablePlantCountIsNotMistakenForOne() {
        val field = row("ownFields", buildJsonObject { put("id", id); put("name", "Leaf") })
        val plant = row("plants", buildJsonObject { put("id", plantId); put("nickname", "Leaf"); put("count", "many") })
        val service = OwnFieldWrites(listOf(field), listOf(plant), context(), CollectionRole.Editor)
        assertFailsWith<IllegalArgumentException> { service.setValue(id, listOf(plantId), "Green") }
    }

    @Test
    fun recordsFromAnotherCollectionAreRefused() {
        val record = RawRecord.read(RecordSpace(RecordOwner.Collection, "other"), "ownFields", """{"id":"$id"}""")
        assertFailsWith<IllegalArgumentException> { OwnFieldWrites(listOf(record), emptyList(), context(), CollectionRole.Editor) }
    }
}

class RespelledOwnFieldWritesTest : OwnFieldWritesTest() {
    override val respelled = true
}
