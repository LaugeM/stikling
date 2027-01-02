package app.stikling.core.propagations

import app.stikling.core.goldenVectors
import app.stikling.core.model.GrowingMedium
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.string
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant
import app.stikling.core.storedRecord
import app.stikling.core.readAs

open class PotUpWritesGoldenVectorsTest {
    /** Whether the stored records have their fields spelled another way. */
    protected open val respelled = false

    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val now = Instant.parse("2026-12-18T07:15:42Z")
    private val today = LocalDate(2026, 12, 18)
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private val batch = RawRecord.read(space, "propagations",
        """{"id":"${id(1)}","nickname":"Cuttings","initialCount":2,"startedOn":"2026-12-04","futureField":42}""")

    private fun request(row: JsonObject) = PotUpRequest(
        count = row.getValue("count").jsonPrimitive.int,
        date = LocalDate.parse(row.getValue("date").jsonPrimitive.content),
        nickname = row["nickname"].string,
        placeId = row["placeId"].string,
        medium = GrowingMedium.valueOf(row.getValue("medium").jsonPrimitive.content),
        potId = row["potId"].string,
        soilMixId = row["soilMixId"].string,
        onePot = row.getValue("onePot").jsonPrimitive.boolean,
        intoPlantId = row["intoPlantId"].string,
        plantIds = row.getValue("plantIds").jsonArray.map { it.jsonPrimitive.content },
        soilBatchId = row["soilBatchId"].string,
    )

    @Test
    fun pottingUpAndNotesWriteTheSameRecordsAsTheWebApp() {
        val cases = wireJson.parseToJsonElement(goldenVectors("pot-up-and-notes")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val name = case.jsonObject.getValue("name").jsonPrimitive.content
            val input = case.jsonObject.getValue("input").jsonObject
            val expected = case.jsonObject.getValue("expected").jsonObject
            val ids = input.getValue("ids").jsonArray.iterator()
            val ctx = WriteContext(space, Instant.parse(input["now"].string!!),
                UtcOffset.parse(input["offset"].string!!).asTimeZone(), input["person"].string) {
                assertTrue(ids.hasNext(), "$name allocated an unexpected id.")
                ids.next().jsonPrimitive.content
            }
            val writes = PotUpWrites(ctx, CollectionRole.valueOf(input["role"].string!!))
            val original = storedRecord(space, "propagations", input.getValue("batch").toString(), respelled)
            fun records(kind: String) = input.getValue(kind).jsonArray.map { projected ->
                // PotUpVectors.cs projects photos from its fake, propagation-only photo input as
                // id/subjectId/takenAt/isReference/deletedAt. Restore this fixture's known scope;
                // real untyped records must NOT inherit this scope (tested separately).
                val row = projected.jsonObject
                val full = if (kind == "photos" && "subjectType" !in row)
                    JsonObject(row + ("subjectType" to JsonPrimitive("Propagation"))) else row
                storedRecord(space, kind, full.toString(), respelled)
            }
            val plants = records("plants")
            val timeline = records("timeline")
            val note = input["note"].string
            val action = {
                if (note != null) listOf(writes.addNote(original, note, input["noteDay"].string?.let(LocalDate::parse)))
                else writes.potUp(original, request(input.getValue("request").jsonObject), plants, records("photos"),
                    records("propagationCareLogs"), timeline)
            }
            val actual = if (expected.getValue("rejected").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(name) { action() }
                emptyList()
            } else action()
            assertFalse(ids.hasNext(), name)
            val stored = (plants + original + timeline).associateBy { it.key }.toMutableMap()
            val rows = actual.map { write ->
                val row = when (write) {
                    is RecordWrite.New -> write.record.also { assertFalse(it.key in stored, name) }
                    is RecordWrite.Edit -> stored.getValue(write.key).edit(write.edits)
                }
                stored[row.key] = row
                row
            }
            for (kind in listOf("plants", "propagations", "timeline", "careLogs")) {
                val wanted = expected.getValue(kind).jsonArray
                val saved = rows.filter { it.key.kind == kind }.map { it.data.readAs(respelled) as JsonObject }
                assertEquals(wanted.size, saved.size, "$name $kind")
                wanted.zip(saved).forEach { (expectedRow, actualRow) ->
                    assertEquals(expectedRow.readAs(respelled), actualRow.readAs(respelled), "$name $kind")
                    if (!respelled && actual.any { it is RecordWrite.New && it.record.data["id"] == actualRow["id"] })
                        assertEquals(expectedRow.toString(), actualRow.toString(), "$name $kind field order")
                }
            }
            assertEquals(expected.values.filterIsInstance<JsonArray>().sumOf { it.size }, rows.size, name)
            if (note != null) assertEquals(original, stored[original.key], name)
        }
    }

    @Test
    fun generatedPlantIdsComeBeforeHistoryAndEditsKeepUnknownFields() {
        var next = 2
        val context = WriteContext(space, now, UtcOffset.ZERO.asTimeZone(), null) { id(next++) }
        val writes = PotUpWrites(context, CollectionRole.Editor).potUp(batch, PotUpRequest(2, today, "Sprig"),
            emptyList(), emptyList(), emptyList(), emptyList())
        val rows = writes.map { if (it is RecordWrite.New) it.record else batch.edit((it as RecordWrite.Edit).edits) }
        assertEquals(listOf(2, 4, 3, 5, 1, 6).map(::id), rows.map { it.key.id })
        assertEquals(JsonPrimitive(42), rows[4].data["futureField"])
        assertEquals(JsonPrimitive("Done"), rows[4].data["stage"])
        assertEquals(JsonPrimitive("2026-12-18T07:15:42+00:00"), rows[4].data["createdAt"])
    }

    @Test
    fun aRetryKeepsUnknownFieldsAndReplacesADeletedCreationEntry() {
        var next = 10
        val context = WriteContext(space, now, UtcOffset.ZERO.asTimeZone(), null) { id(next++) }
        val writes = PotUpWrites(context, CollectionRole.Editor)
        val child = RawRecord.read(space, "plants",
            """{"id":"${id(2)}","fromPropagationId":"${id(1)}","extra":{"value":true}}""")
        val removed = RawRecord.read(space, "timeline",
            """{"id":"${id(3)}","subjectId":"${id(2)}","kind":"Created","deletedAt":"$now"}""")
        val request = PotUpRequest(1, today, "Sprig", plantIds = listOf(id(2)))
        val rows = writes.potUp(batch, request, listOf(child), emptyList(), emptyList(), listOf(removed))
        val retry = assertIs<RecordWrite.Edit>(rows.first())
        assertEquals(child.key, retry.key)
        assertEquals(child.data["extra"], child.edit(retry.edits).data["extra"])
        val created = assertIs<RecordWrite.New>(rows[1]).record
        assertEquals("Created", created.data["kind"].string)
        assertEquals(id(2), created.data["subjectId"].string)
    }

    @Test
    fun aRetryCannotReplaceAnUnrelatedPlantOrReuseOneIdForTwoPots() {
        val context = WriteContext(space, now, UtcOffset.ZERO.asTimeZone(), null) { fail("Unexpected id.") }
        val writes = PotUpWrites(context, CollectionRole.Editor)
        val unrelated = RawRecord.read(space, "plants", """{"id":"${id(2)}","nickname":"Existing"}""")
        val request = PotUpRequest(1, today, "Sprig", plantIds = listOf(id(2)))
        assertFailsWith<IllegalArgumentException> {
            writes.potUp(batch, request, listOf(unrelated), emptyList(), emptyList(), emptyList())
        }
        assertFailsWith<IllegalArgumentException> {
            writes.potUp(batch, request.copy(count = 2, plantIds = listOf(id(2), id(2))),
                emptyList(), emptyList(), emptyList(), emptyList())
        }
    }

    @Test
    fun aHelperNeedsAnIdentityAndEveryInputMustBelongToThisCollection() {
        val context = WriteContext(space, now, UtcOffset.ZERO.asTimeZone(), null) { fail("Unexpected id.") }
        assertFailsWith<IllegalArgumentException> { PotUpWrites(context, CollectionRole.Helper).addNote(batch, "Leaf") }
        val elsewhere = RecordSpace(RecordOwner.Collection, "other")
        val photo = RawRecord.read(elsewhere, "photos", """{"id":"${id(6)}"}""")
        val writes = PotUpWrites(context, CollectionRole.Editor)
        assertFailsWith<IllegalArgumentException> {
            writes.potUp(batch, PotUpRequest(1, today, "Leaf", plantIds = listOf(id(2))), emptyList(),
                listOf(photo), emptyList(), emptyList())
        }
        assertFailsWith<IllegalArgumentException> {
            writes.addNote(RawRecord.read(elsewhere, "propagations", batch.json), "Leaf")
        }
        assertFailsWith<IllegalArgumentException> {
            PotUpWrites(context.copy(space = RecordSpace(RecordOwner.Person, "person")), CollectionRole.Editor)
        }
    }
}

class RespelledPotUpWritesGoldenVectorsTest : PotUpWritesGoldenVectorsTest() {
    override val respelled = true
}
