package app.stikling.core.propagations

import app.stikling.core.goldenVectors
import app.stikling.core.model.PropagationStage
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.SyncRules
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
    fun aStageChangeDoesNotReopenAFinishedBatchOrChangeADeletedOne() {
        val ctx = context("2026-01-15T09:00:00Z")
        for (row in listOf(batch("Stage" to "Done"), batch("DeletedAt" to "2026-01-14T09:00:00Z"))) {
            assertFailsWith<IllegalArgumentException> {
                PropagationWrites.setStage(row, PropagationStage.Rooting, true, CollectionRole.Editor, ctx)
            }
        }
        val named = batch("NameNote" to "Written on the other phone")
        assertTrue(PropagationWrites.setNameNote(named, "Copied note", CollectionRole.Editor, ctx).isEmpty())
    }

    @Test
    fun changingAnOlderBatchPreservesItsSpellingAndTheDatesInItsHistory() {
        val ctx = context("2026-01-15T09:00:00Z")
        val row = batch("Stage" to "Rooting", "FirstRootOn" to "2026-01-10", "FutureField" to "untouched",
            "UpdatedAt" to "2026-01-15T09:00:05+00:00")
        val writes = PropagationWrites.setStage(row, PropagationStage.Rooted, true, CollectionRole.Editor, ctx)
        val saved = edited(row, writes)
        assertEquals(JsonPrimitive("Rooted"), saved["Stage"])
        assertEquals(saved["Stage"], saved["stage"])
        assertEquals(JsonPrimitive("2026-01-15T09:00:05.0000001+00:00"), saved["UpdatedAt"])
        assertEquals(saved["UpdatedAt"], saved["updatedAt"])
        assertEquals(JsonPrimitive("2026-01-10"), saved["FirstRootOn"])
        assertEquals(JsonPrimitive("untouched"), saved["FutureField"])
        assertEquals(JsonPrimitive("Stage: Rooted (was Rooting)"),
            writes.filterIsInstance<RecordWrite.New>().single().record.data["text"])
    }

    @Test
    fun aStageChangeAdvancesPastBothTheWebAndTheSyncTimestamp() {
        val ctx = context("2026-01-15T09:00:00Z")
        val past = "2026-01-15T08:59:59Z"
        val future = "2026-01-15T09:00:05Z"
        for ((exact, alias) in listOf(past to future, future to past)) {
            val row = batch("updatedAt" to exact, "UpdatedAt" to alias)
            val writes = PropagationWrites.setStage(row, PropagationStage.Rooting, false, CollectionRole.Editor, ctx)
            val saved = row.edit(writes.filterIsInstance<RecordWrite.Edit>().single().edits)
            assertEquals(JsonPrimitive("2026-01-15T09:00:05.0000001+00:00"), saved.data["updatedAt"])
            assertEquals(saved.data["updatedAt"], saved.data["UpdatedAt"])
            assertFalse(SyncRules.shouldApplyPull(row.json, saved.json, ctx.zone))
        }
        // Keep the offset of the previous timestamp when moving forward by a tick.
        val offsetRow = batch("updatedAt" to "2026-01-15T10:00:05+01:00", "UpdatedAt" to past)
        val offsetResult = edited(offsetRow, PropagationWrites.setStage(offsetRow, PropagationStage.Rooting,
            false, CollectionRole.Editor, ctx))
        assertEquals(JsonPrimitive("2026-01-15T10:00:05.0000001+01:00"), offsetResult["updatedAt"])
        // A severely wrong clock is corrected as in the sync rules.
        val wrongClock = batch("updatedAt" to "2026-01-20T09:00:00Z", "UpdatedAt" to past)
        val corrected = edited(wrongClock, PropagationWrites.setStage(wrongClock, PropagationStage.Rooting,
            false, CollectionRole.Editor, ctx))
        assertEquals(JsonPrimitive("2026-01-15T09:00:00+00:00"), corrected["UpdatedAt"])
        assertEquals(corrected["UpdatedAt"], corrected["updatedAt"])
        // An outlier in the alias must not hide a small clock difference in the sync field.
        val mixed = batch("updatedAt" to future, "UpdatedAt" to "2026-01-20T09:00:00Z")
        val kept = mixed.edit(PropagationWrites.setStage(mixed, PropagationStage.Rooting, false,
            CollectionRole.Editor, ctx).filterIsInstance<RecordWrite.Edit>().single().edits)
        assertEquals(JsonPrimitive("2026-01-15T09:00:05.0000001+00:00"), kept.data["updatedAt"])
        assertEquals(kept.data["updatedAt"], kept.data["UpdatedAt"])
        assertFalse(SyncRules.shouldApplyPull(mixed.json, kept.json, ctx.zone))
    }

    @Test
    fun theLastSpellingDecidesWhetherABatchIsDeleted() {
        val ctx = context("2026-01-15T09:00:00Z")
        val day = LocalDate(2026, 1, 15)
        val whenDeleted = JsonPrimitive("2026-01-14T09:00:00Z")
        val restored = RawRecord.read(space, "propagations", JsonObject(batch().data +
            mapOf("deletedAt" to whenDeleted, "DeletedAt" to JsonNull)).toString())
        val saved = restored.editToSave(PropagationWrites.setStage(restored, PropagationStage.Rooting, true,
            CollectionRole.Editor, ctx).filterIsInstance<RecordWrite.Edit>().single().edits).data
        assertEquals(JsonNull, saved["deletedAt"])
        assertEquals(JsonNull, saved["DeletedAt"])
        run {
            val row = RawRecord.read(space, "propagations", JsonObject(batch().data +
                mapOf("deletedAt" to JsonNull, "DeletedAt" to whenDeleted)).toString())
            assertFailsWith<IllegalArgumentException> {
                PropagationWrites.setStage(row, PropagationStage.Rooting, true, CollectionRole.Editor, ctx)
            }
            assertFailsWith<IllegalArgumentException> {
                PropagationWrites.recordMilestone(row, PropagationMilestone.FirstLeaf, day, CollectionRole.Editor, ctx)
            }
            assertFailsWith<IllegalArgumentException> {
                PropagationWrites.saveDate(row, PropagationDate.FirstRoot, day, CollectionRole.Editor, ctx)
            }
            assertTrue(PropagationWrites.setNameNote(row, "Locality", CollectionRole.Editor, ctx).isEmpty())
        }
        val live = RawRecord.read(space, "propagations", JsonObject(batch().data + ("DeletedAt" to JsonNull)).toString())
        assertTrue(PropagationWrites.setStage(live, PropagationStage.Rooting, true, CollectionRole.Editor, ctx).isNotEmpty())
    }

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
        // The clock is two minutes before the UTC reading, so it is less than a day behind, and without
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
