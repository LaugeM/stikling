package app.stikling.core.propagations

import app.stikling.core.goldenVectors
import app.stikling.core.model.PropagationStage
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class PropagationWritesGoldenVectorsTest {
    @Test
    fun noActionWritesPropagationDataToAPersonPartition() {
        val space = RecordSpace(RecordOwner.Person, "synthetic-person")
        val id = "abcdef00-1234-4567-89ab-000000000101"
        val context = WriteContext(space, Instant.parse("2026-12-18T07:15:42Z"), UtcOffset.ZERO.asTimeZone(), null) {
            fail("A partition mismatch must not allocate a timeline id.")
        }
        val record = RawRecord.read(space, "propagations", """{"id":"$id","nickname":"Paper cutting","startedOn":"2026-11-01"}""")
        assertFailsWith<IllegalArgumentException> { PropagationWrites.setStage(record, PropagationStage.Rooting, true, CollectionRole.Editor, context) }
        assertFailsWith<IllegalArgumentException> { PropagationWrites.recordMilestone(record, PropagationMilestone.FirstLeaf, null, CollectionRole.Editor, context) }
        assertFailsWith<IllegalArgumentException> { PropagationWrites.setNameNote(record, "Label", CollectionRole.Editor, context) }
    }

    @Test
    fun eachActionWritesTheSameBatchAndHistoryAsTheWebService() {
        val cases = wireJson.parseToJsonElement(goldenVectors("propagation-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            fun text(key: String) = input.getValue(key).jsonPrimitive.content
            val space = RecordSpace(RecordOwner.Collection, "synthetic-collection")
            val ctx = WriteContext(space, Instant.parse(text("now")), UtcOffset(hours = 1).asTimeZone(), text("person")) { text("nextId") }
            val record = RawRecord.read(space, "propagations", input.getValue("record").toString())
            val role = enumValueOf<CollectionRole>(text("role"))
            val value = text("value")
            val writes = try {
                when (text("action")) {
                    "stage" -> PropagationWrites.setStage(record, enumValueOf<PropagationStage>(value),
                        input.getValue("seen").jsonPrimitive.boolean, role, ctx)
                    "milestone" -> PropagationWrites.recordMilestone(record, enumValueOf<PropagationMilestone>(value),
                        input["day"]?.jsonPrimitive?.contentOrNull?.let(LocalDate::parse), role, ctx)
                    "nameNote" -> PropagationWrites.setNameNote(record, value, role, ctx)
                    else -> fail("Unknown action: $name")
                }
            } catch (e: IllegalArgumentException) {
                assertTrue(expected.getValue("refused").jsonPrimitive.boolean, "$name: ${e.message}")
                assertTrue(expected.getValue("propagations").jsonArray.isEmpty(), name)
                assertTrue(expected.getValue("timeline").jsonArray.isEmpty(), name)
                continue
            }
            assertFalse(expected.getValue("refused").jsonPrimitive.boolean, name)
            val actual = writes.map { write -> when (write) {
                is RecordWrite.New -> write.record
                is RecordWrite.Edit -> {
                    assertEquals(record.key, write.key, name)
                    record.edit(write.edits).also { assertEquals(record.data["futureField"], it.data["futureField"], name) }
                }
            } }
            for (kind in listOf("propagations", "timeline")) {
                val rows = actual.filter { it.key.kind == kind }.map { it.data }
                val wanted = expected.getValue(kind).jsonArray.map { it.jsonObject }
                assertEquals(wanted, rows, "$name: $kind")
                if (kind == "timeline") wanted.zip(rows).forEach { (w, r) ->
                    assertEquals(w.keys.toList(), r.keys.toList(), "$name: field order")
                    assertEquals(w.toString(), r.toString(), "$name: nested history wire order")
                }
            }
        }
    }
}
