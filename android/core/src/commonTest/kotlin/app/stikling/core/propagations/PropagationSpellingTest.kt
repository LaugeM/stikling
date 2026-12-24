package app.stikling.core.propagations

import app.stikling.core.model.PropagationCareKind
import app.stikling.core.model.PropagationStage
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

/** A delete, or the batch a plant came from, can be stored under another spelling. The last one counts. */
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
}
