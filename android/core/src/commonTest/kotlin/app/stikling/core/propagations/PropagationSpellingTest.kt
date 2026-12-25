package app.stikling.core.propagations

import app.stikling.core.measurements.MeasureKind
import app.stikling.core.measurements.MeasureValue
import app.stikling.core.measurements.MeasurementWrites
import app.stikling.core.model.Propagation
import app.stikling.core.model.PropagationCareKind
import app.stikling.core.model.PropagationCareLog
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

/** A field can be stored under another spelling too. The last one is read, so a write must reach it. */
class PropagationSpellingTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic-collection")
    private val today = LocalDate(2026, 12, 18)
    private var next = 10
    private val context = WriteContext(space, Instant.parse("2026-12-18T07:15:42Z"), TimeZone.UTC, null) { id(next++) }
    private val gone = """"deletedAt":null,"DeletedAt":"2026-12-17T10:00:00Z""""

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun record(kind: String, n: Int, fields: String) =
        RawRecord.read(space, kind, """{"id":"${id(n)}",$fields}""")

    private fun batch(extra: String = """"deletedAt":null""") = record(
        "propagations", 1,
        """"nickname":"Paper cutting","initialCount":3,"startedOn":"2026-01-03","stage":"Started","type":"Cutting","medium":"Water",$extra""",
    )

    private fun potUp(batch: RawRecord, request: PotUpRequest, plants: List<RawRecord> = emptyList(),
        timeline: List<RawRecord> = emptyList()) =
        PotUpWrites(context, CollectionRole.Editor).potUp(batch, request, plants, emptyList(), emptyList(), timeline)

    @Test
    fun finishedBatchesRefuseCareAlsoWhenTheLastStageIsANumber() {
        for (stage in listOf("3", "4", "\"dOnE\"")) {
            assertFailsWith<IllegalArgumentException> {
                PropagationCareWrites.log(batch(""""Stage":$stage"""), PropagationCareKind.ChangedWater,
                    today, null, null, emptyList(), CollectionRole.Editor, context)
            }
        }
    }

    @Test
    fun aBatchDeletedInAnotherSpellingIsNotWritten() {
        val batch = batch(gone)
        assertFailsWith<IllegalArgumentException> { PotUpWrites(context, CollectionRole.Editor).addNote(batch, "Leaf") }
        assertFailsWith<IllegalArgumentException> { potUp(batch, PotUpRequest(1, today, "Sprig")) }
        assertFailsWith<IllegalArgumentException> {
            PropagationCareWrites.log(batch, PropagationCareKind.ChangedWater, today, null, null, emptyList(),
                CollectionRole.Editor, context)
        }
        assertFailsWith<IllegalArgumentException> {
            PropagationWrites.setStage(batch, PropagationStage.Rooting, false,
                CollectionRole.Editor, context)
        }
        assertTrue(PropagationWrites.setNameNote(batch, "Leaf", CollectionRole.Editor, context).isEmpty())
    }

    @Test
    fun aCareEntryDeletedInAnotherSpellingIsNotDeletedAgain() {
        val entry = record("propagationCareLogs", 5, gone)
        assertTrue(PropagationCareWrites.delete(entry, CollectionRole.Editor, context).isEmpty())
    }

    @Test
    fun aPlantDeletedInAnotherSpellingIsNotPottedUpAgain() {
        val child = record("plants", 2, """"fromPropagationId":"${id(1)}",$gone""")
        assertFailsWith<IllegalArgumentException> {
            potUp(batch(), PotUpRequest(1, today, "Sprig", plantIds = listOf(id(2))), listOf(child))
        }
    }

    @Test
    fun aRetryKnowsItsPlantByTheLastSpellingOfTheBatch() {
        val child = record("plants", 2, """"fromPropagationId":"${id(7)}","FromPropagationId":"${id(1)}"""")
        val writes = potUp(batch(), PotUpRequest(1, today, "Sprig", plantIds = listOf(id(2))), listOf(child))
        assertEquals(child.key, assertIs<RecordWrite.Edit>(writes.first()).key)
    }

    @Test
    fun aCreatedEntryDeletedInAnotherSpellingIsMadeAnew() {
        val child = record("plants", 2, """"fromPropagationId":"${id(1)}"""")
        val removed = record("timeline", 3, """"subjectId":"${id(2)}","kind":"Created",$gone""")
        val writes = potUp(batch(), PotUpRequest(1, today, "Sprig", plantIds = listOf(id(2))), listOf(child),
            listOf(removed))
        assertTrue(writes.filterIsInstance<RecordWrite.New>().any {
            it.record.data["kind"]?.jsonPrimitive?.content == "Created" &&
                it.record.data["subjectId"]?.jsonPrimitive?.content == id(2)
        })
    }

    @Test
    fun soilDeletedInAnotherSpellingIsNotOfferedOrCounted() {
        val batches = listOf(
            record("soilBatches", 2, """"soilMixId":"${id(9)}","mixedOn":"2026-12-01""""),
            record("soilBatches", 3, """"soilMixId":"${id(9)}","mixedOn":"2026-12-10",$gone"""),
        )
        val mixings = listOf(
            record("batchMixings", 4, """"batchId":"${id(2)}","litres":2"""),
            record("batchMixings", 5, """"batchId":"${id(2)}","litres":3,$gone"""),
        )
        val offered = PotUpSheetRules.soilBatches(id(9), null, batches, mixings, TimeZone.UTC)
        assertEquals(listOf(id(2) to 2.0), offered.map { it.id to it.litres })
        assertEquals(id(2), PotUpSheetRules.newestBatch(id(9), batches, mixings, TimeZone.UTC))
    }

    /** Every spelling of [field] after the write to [record], as one value when they agree. */
    private fun spellings(record: RawRecord, writes: List<RecordWrite>, field: String): Map<String, String?> {
        val edits = writes.filterIsInstance<RecordWrite.Edit>().filter { it.key == record.key }.flatMap { it.edits }
        return record.editToSave(edits).data.filterKeys { it.equals(field, ignoreCase = true) }
            .mapValues { it.value.jsonPrimitive.contentOrNull }
    }

    private fun both(field: String, value: String?) =
        mapOf(field to value, field.replaceFirstChar { it.uppercaseChar() } to value)

    @Test
    fun aStageIsWrittenInTheSpellingTheAppUses() {
        val batch = batch(""""Stage":"Started","deletedAt":null""")
        val writes = PropagationWrites.setStage(batch, PropagationStage.Rooting, false, CollectionRole.Editor, context)
        assertEquals(mapOf("stage" to "Rooting"), spellings(batch, writes, "stage"))
    }

    @Test
    fun aRecordedRootIsWrittenInOneSpelling() {
        val batch = batch(""""FirstRootOn":null,"UpdatedAt":"2026-12-01T10:00:00Z","deletedAt":null""")
        val writes = PropagationWrites.recordMilestone(batch, PropagationMilestone.FirstRoot, today,
            CollectionRole.Editor, context)
        assertEquals(mapOf("firstRootOn" to "2026-12-18"), spellings(batch, writes, "firstRootOn"))
        assertEquals(mapOf("stage" to "Rooting"), spellings(batch, writes, "stage"))
        assertEquals(both("updatedAt", "2026-12-18T07:15:42+00:00"), spellings(batch, writes, "updatedAt"))
    }

    @Test
    fun aRemovedDateLeavesNoOlderSpelling() {
        val batch = batch(""""FirstLeafOn":"2026-02-01","deletedAt":null""")
        val writes = PropagationWrites.saveDate(batch, PropagationDate.FirstLeaf, null, CollectionRole.Editor, context)
        assertEquals(mapOf<String, String?>("firstLeafOn" to null), spellings(batch, writes, "firstLeafOn"))
    }

    @Test
    fun aNameNoteIsWrittenInOneSpelling() {
        val batch = batch(""""NameNote":"","deletedAt":null""")
        val writes = PropagationWrites.setNameNote(batch, "From a friend", CollectionRole.Editor, context)
        assertEquals(mapOf("nameNote" to "From a friend"), spellings(batch, writes, "nameNote"))
    }

    @Test
    fun countsAreLeftInTheSpellingThatIsReadAlone() {
        val batch = batch(""""failedCount":0,"FailedCount":1,"deletedAt":null""")
        val writes = PropagationOutcomes(context, CollectionRole.Editor).markFailed(batch, 1)
        assertEquals(mapOf("FailedCount" to "2"), spellings(batch, writes, "failedCount"))
    }

    @Test
    fun countingKeepsTheTimeThatSyncReads() {
        val batch = batch(""""updatedAt":"2026-12-01T10:00:00Z","UpdatedAt":"2026-12-02T10:00:00Z","deletedAt":null""")
        val writes = PropagationOutcomes(context, CollectionRole.Editor).markFailed(batch, 1)
        assertEquals(both("updatedAt", "2026-12-18T07:15:42+00:00"), spellings(batch, writes, "updatedAt"))
    }

    @Test
    fun pottingUpCountsInOneSpelling() {
        val batch = batch(""""PottedUpCount":1,"deletedAt":null""")
        val writes = potUp(batch, PotUpRequest(1, today, "Sprig"))
        assertEquals(mapOf("pottedUpCount" to "2"), spellings(batch, writes, "pottedUpCount"))
    }

    @Test
    fun joiningAPotCountsItsPlantsInOneSpelling() {
        val pot = record("plants", 2, """"nickname":"Windowsill","medium":"Soil","count":2,"Count":4,"deletedAt":null""")
        val writes = potUp(batch(), PotUpRequest(1, today, "Sprig", intoPlantId = id(2)), listOf(pot))
        assertEquals(mapOf("count" to "5"), spellings(pot, writes, "count"))
    }

    @Test
    fun careOnABatchFinishedInAnotherSpellingIsRefused() {
        assertFailsWith<IllegalArgumentException> {
            PropagationCareWrites.log(batch(""""Stage":"Done","deletedAt":null"""), PropagationCareKind.ChangedWater,
                today, null, null, emptyList(), CollectionRole.Editor, context)
        }
    }

    @Test
    fun aLaterSpellingSaysABatchAndItsCareAreNotDeleted() {
        val back = """"deletedAt":"2026-12-17T10:00:00Z","DeletedAt":null"""
        val reader = RecordReader(TimeZone.UTC)
        assertNotNull(reader.decode<Propagation>(batch(back).data))
        val entry = record("propagationCareLogs", 5, """"propagationId":"${id(1)}","occurredOn":"2026-12-01",$back""")
        assertNotNull(reader.decode<PropagationCareLog>(entry.data))

        val writes = PropagationCareWrites.delete(entry, CollectionRole.Editor, context)
        val deleted = spellings(entry, writes, "deletedAt")
        assertEquals(setOf("deletedAt", "DeletedAt"), deleted.keys)
        assertTrue(deleted.values.all { it != null && it.startsWith("2026-12-18") })
    }

    private val twice = """"updatedAt":"2026-12-01T10:00:00Z","UpdatedAt":"2026-12-02T10:00:00Z","deletedAt":null,"DeletedAt":null"""

    private fun height(n: Int, value: Int) = record("measurements", n,
        """"subjectType":"Propagation","subjectId":"${id(1)}","entryId":"${id(5)}","kind":"Height","value":$value,
            "measuredAt":"2026-12-01T10:00:00Z",$twice""")

    @Test
    fun correctedMeasurementsKeepTheTimeThatSyncReads() {
        val entry = record("timeline", 5, """"subjectType":"Propagation","subjectId":"${id(1)}","kind":"Change",
            "event":"Measured","text":"Measured: 4 cm tall","occurredAt":"2026-12-01T10:00:00Z",$twice""")
        val newest = height(6, 4)
        val double = height(7, 3)

        val writes = MeasurementWrites(context, CollectionRole.Editor)
            .set(entry, listOf(MeasureValue(MeasureKind.Height, null, JsonPrimitive(9))), listOf(newest, double), emptyList())

        val now = both("updatedAt", "2026-12-18T07:15:42+00:00")
        for (row in listOf(entry, newest, double)) assertEquals(now, spellings(row, writes, "updatedAt"))
        assertEquals(both("deletedAt", "2026-12-18T07:15:42+00:00"), spellings(double, writes, "deletedAt"))
    }

    @Test
    fun measurementsDeletedWithTheirEntryAreDeletedForSyncToo() {
        val row = height(6, 4)
        val writes = MeasurementWrites(context, CollectionRole.Editor).removeForEntry(id(5), listOf(row))
        assertEquals(both("deletedAt", "2026-12-18T07:15:42+00:00"), spellings(row, writes, "deletedAt"))
        assertEquals(both("updatedAt", "2026-12-18T07:15:42+00:00"), spellings(row, writes, "updatedAt"))
    }
}
