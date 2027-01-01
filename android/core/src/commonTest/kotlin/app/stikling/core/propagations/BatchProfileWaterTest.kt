package app.stikling.core.propagations

import app.stikling.core.crosses.matchesGerminationDraft
import app.stikling.core.model.*
import app.stikling.core.storage.*
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*
import kotlin.test.*

class BatchProfileWaterTest {
    private fun id(n: Int) = "dc220000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private val space = RecordSpace(RecordOwner.Collection, id(12))
    private val day = LocalDate(2026, 12, 4)
    private fun record(kind: String, i: Int = 1, vararg fields: Pair<String, JsonElement>) =
        RawRecord.read(space, kind, buildJsonObject { put("id", id(i)); fields.forEach { (k,v) -> put(k,v) } }.toString())
    private fun receipt(vararg extra: Pair<String,JsonElement>) = record("germinationTests", 1,
        "seedLotId" to JsonPrimitive(id(2)), "testedOn" to JsonPrimitive(day.toString()), "sown" to JsonPrimitive(8),
        "cameUp" to JsonPrimitive(2), "note" to JsonPrimitive("Test"), *extra)
    private fun match(row: RawRecord) = row.matchesGerminationDraft(id(2), day, 8, 2, " Test ")

    @Test fun matchingReceiptIgnoresIrrelevantNewFieldsAndTrimsTheNote() =
        assertTrue(match(receipt("nextVersion" to JsonPrimitive(91))))
    @Test fun tombstoneIsNotASuccessfulRetry() =
        assertFalse(match(receipt("deletedAt" to JsonPrimitive("2026-12-05T00:00:00Z"))))
    @Test fun ambiguousDeletedAliasesAreNotASuccessfulRetry() =
        assertFalse(match(receipt("deletedAt" to JsonPrimitive("2026-12-05T00:00:00Z"), "DeletedAt" to JsonNull)))
    @Test fun changedFieldsOrAnotherLotAreNotReceipts() {
        for (pair in listOf("SOWN" to JsonPrimitive(9), "cameUp" to JsonPrimitive(3),
            "testedOn" to JsonPrimitive("2026-12-02"), "note" to JsonPrimitive("Later"), "seedLotId" to JsonPrimitive(id(3)),
            "Id" to JsonPrimitive(id(8)))) assertFalse(match(receipt(pair)), pair.first)
    }
    @Test fun noNoteAndAnEmptyNoteAreEquivalentButNotCorruptNewData() {
        assertTrue(receipt("note" to JsonNull).matchesGerminationDraft(id(2), day, 8, 2, " "))
        assertFalse(receipt("note" to JsonObject(emptyMap())).matchesGerminationDraft(id(2), day, 8, 2, null))
    }

    private fun child(i: Int = 1, vararg fields: Pair<String,JsonElement>) = record("plants",i,
        "fromPropagationId" to JsonPrimitive(id(2)), "nickname" to JsonPrimitive("Sprout"), *fields)
    private fun read(raw: RawRecord) = batchChild(raw, space, id(2), "en", null)
    @Test fun actualParentAndOwnerRequiredEvenWhenDifferentRecordsContainTheSameId() {
        assertEquals(id(1), read(child())?.id)
        assertNull(read(child(1,"fromPropagationId" to JsonPrimitive(id(8)), "notes" to JsonPrimitive(id(2)))))
        assertNull(batchChild(child(), space.copy(id=id(9)), id(2), "en", null))
        assertNull(read(record("pollen", 1, "fromPropagationId" to JsonPrimitive(id(2)))))
    }
    @Test fun deletedAndAmbiguousNamesNeverOpenTheWrongPlant() {
        assertNull(read(child(1,"DeletedAt" to JsonPrimitive("2026-12-04T00:00:00Z"))))
        assertNull(read(child(1,"Id" to JsonPrimitive(id(4)))))
    }
    @Test fun activeBatchSortsByNameFinishedBatchPutsRemainingPlantsFirst() {
        val z = read(child(1, "nickname" to JsonPrimitive("Zulu")))!!
        val a = read(child(3, "nickname" to JsonPrimitive("Alfa"), "status" to JsonPrimitive("Sold")))!!
        assertEquals(listOf(a,z),orderedBatchChildren(listOf(z,a),false,"da"))
        assertEquals(listOf(z,a),orderedBatchChildren(listOf(a,z),true,"en"))
    }
    @Test fun unknownStatusIsNotShownAsActiveAndFosterPlantsAreNotDiscarded() {
        val child = read(child(1, "status" to JsonPrimitive(91), "livesElsewhere" to JsonPrimitive(true), "livesWith" to JsonPrimitive("Guest")))!!
        assertNull(child.status); assertEquals("91",child.statusWire); assertTrue(child.elsewhere); assertEquals("Guest",child.livesWith)
    }
    private fun care(d: Int, k: PropagationCareKind) = BatchCare(LocalDate(2026,12,d), null, k, null, null)
    @Test fun latestOfEachWaterActionSurvivesAChangeOfMedium() {
        val logs = listOf(care(1,PropagationCareKind.ChangedWater),care(3,PropagationCareKind.Watered),care(4,PropagationCareKind.ChangedWater))
        val f=batchWaterFacts(logs,GrowingMedium.Soil,7,true,true)
        assertEquals(LocalDate(2026,12,3),f.watered);assertEquals(day,f.changed);assertNull(f.interval);assertFalse(f.offerReminder)
    }
    @Test fun onlyActiveEditableWaterOrCormRiserOffersANewReminder() {
        for (m in listOf(GrowingMedium.Water,GrowingMedium.CormRiser)) {
            assertTrue(batchWaterFacts(emptyList(),m,null,true,true).offerReminder)
            assertFalse(batchWaterFacts(emptyList(),m,null,true,false).offerReminder)
            assertFalse(batchWaterFacts(emptyList(),m,null,false,true).offerReminder)
            assertEquals(6,batchWaterFacts(emptyList(),m,6,false,false).interval)
        }
    }
    @Test fun emptyCareDoesNotInventADate() {
        val f=batchWaterFacts(emptyList(),GrowingMedium.Other,null,true,true)
        assertEquals(BatchWaterFacts(null,null,null,false), f)
    }
}
