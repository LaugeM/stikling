package app.stikling.core.propagations

import app.stikling.core.goldenVectors
import app.stikling.core.model.PropagationStage
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class PropagationWritesGoldenVectorsTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic-collection")
    private val zone = UtcOffset(hours = 1).asTimeZone()

    private fun context(now: String, zone: TimeZone = this.zone) =
        WriteContext(space, Instant.parse(now), zone, "abcdef00-1234-4567-89ab-000000000007") {
            "abcdef00-1234-4567-89ab-000000000101"
        }

    private fun batch(vararg extra: Pair<String, String>): RawRecord {
        val base = JsonObject(mapOf(
            "id" to JsonPrimitive("abcdef00-1234-4567-89ab-000000000201"),
            "nickname" to JsonPrimitive("Paper cutting"),
            "initialCount" to JsonPrimitive(3),
            "startedOn" to JsonPrimitive("2026-01-03"),
            "stage" to JsonPrimitive("Started"),
            "type" to JsonPrimitive("Cutting"),
            "medium" to JsonPrimitive("Water"),
            "createdAt" to JsonPrimitive("2026-01-03T09:00:00+00:00"),
            "updatedAt" to JsonPrimitive("2026-01-10T09:00:00+00:00"),
            "deletedAt" to JsonNull,
        ))
        val fields = extra.fold(base) { obj, (key, value) -> JsonObject(obj + (key to JsonPrimitive(value))) }
        return RawRecord.read(space, "propagations", fields.toString())
    }

    private fun edited(record: RawRecord, writes: List<RecordWrite>) =
        record.edit(writes.filterIsInstance<RecordWrite.Edit>().single().edits).data

    @Test
    fun aStageInAnotherLetterCaseMovesTheBatch() {
        val record = batch("stage" to "started")
        val after = edited(record, PropagationWrites.setStage(record, PropagationStage.Rooting, false,
            CollectionRole.Editor, context("2026-01-15T09:00:00Z")))
        assertEquals(JsonPrimitive("Rooting"), after["stage"])
    }

    @Test
    fun aMediumInAnotherLetterCaseKeepsTheSoilMix() {
        val mix = "abcdef00-1234-4567-89ab-000000000081"
        val batchId = "abcdef00-1234-4567-89ab-000000000082"
        val record = batch("medium" to "soil", "soilMixId" to mix, "soilBatchId" to batchId)
        val after = edited(record, PropagationWrites.setStage(record, PropagationStage.Rooted, false,
            CollectionRole.Editor, context("2026-01-15T09:00:00Z")))
        assertEquals(JsonPrimitive(mix), after["soilMixId"])
        assertEquals(JsonPrimitive(batchId), after["soilBatchId"])
    }

    @Test
    fun aTypeInAnotherLetterCaseRecordsGermination() {
        val record = batch("type" to "seed")
        val after = edited(record, PropagationWrites.setStage(record, PropagationStage.Rooting, true,
            CollectionRole.Editor, context("2026-01-15T09:00:00Z")))
        assertEquals(JsonPrimitive("2026-01-15"), after["firstGerminatedOn"])
        assertFalse(after.containsKey("firstRootOn"))
    }

    @Test
    fun aNumberedQualifierIsReadAsItsEnum() {
        // "0" is Cf, which needs a species, so the save is refused where the text "0" matched nothing.
        val record = RawRecord.read(space, "propagations", """{"id":"abcdef00-1234-4567-89ab-000000000201",
            "genus":"Hoya","nameQualifier":"0","initialCount":3,"startedOn":"2026-01-03","stage":"Started",
            "type":"Cutting","medium":"Water","createdAt":"2026-01-03T09:00:00+00:00",
            "updatedAt":"2026-01-10T09:00:00+00:00","deletedAt":null}""")
        assertFailsWith<IllegalArgumentException> {
            PropagationWrites.setStage(record, PropagationStage.Rooting, false,
                CollectionRole.Editor, context("2026-01-15T09:00:00Z"))
        }
    }

    @Test
    fun anOffsetLessStampIsReadInTheContextZone() {
        // Copenhagen is an hour ahead of UTC in January, so the stored text reads as 09:00 there.
        // The clock is two minutes before the UTC reading, inside the five-minute skew, so without
        // the zone the stamp would advance one tick past 10:00 instead of taking the clock.
        val record = batch("updatedAt" to "2026-01-15T10:00:00")
        val copenhagen = context("2026-01-15T09:58:00Z", TimeZone.of("+01:00"))
        val after = edited(record, PropagationWrites.setStage(record, PropagationStage.Rooting, false,
            CollectionRole.Editor, copenhagen))
        assertEquals(JsonPrimitive("2026-01-15T09:58:00+00:00"), after["updatedAt"])
    }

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
