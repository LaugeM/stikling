package app.stikling.core.propagations

import app.stikling.core.goldenVectors
import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.TodayStore
import app.stikling.core.today.WriteContext
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class BatchEndSheetTest {
    private val today = LocalDate(2026, 12, 18)
    private val id = "00000000-0000-0000-0000-000000000101"
    private val space = RecordSpace(RecordOwner.Collection, "collection")
    private fun data(raw: String, role: CollectionRole = CollectionRole.Editor) =
        BatchEndSheetLoader.read(wireJson.parseToJsonElement(raw).jsonObject, role, today, null, TimeZone.UTC)
    private val fresh get() = """{"id":"$id","nickname":"Test batch","initialCount":3,"startedOn":"2026-12-01"}"""

    @Test
    fun theThreeFormsMatchTheRealWebExamples() {
        val cases = wireJson.parseToJsonElement(goldenVectors("batch-end-sheets")).jsonObject.getValue("cases").jsonArray
        assertEquals(6, cases.size)
        for (c in cases.map { it.jsonObject }) {
            val i = c.getValue("input").jsonObject
            val e = c.getValue("expected").jsonObject
            val d = assertNotNull(data(i.getValue("batch").toString()))
            val count = i.getValue("count").jsonPrimitive.int
            val price = i["price"]?.jsonPrimitive?.contentOrNull
            val values = buildJsonObject {
                put("openingCount", d.defaultCount); put("day", d.defaultDate.toString()); put("remaining", d.batch.remainingCount)
                put("spare", d.spare); put("finishes", d.finishes(count)); put("countOk", d.countIsValid(count))
                put("priceOk", BatchEndRules.priceIsValid(i.getValue("sold").jsonPrimitive.boolean, price)); put("maxSplit", d.maxSplit)
                put("splitOk", d.splitCountIsValid(count)); put("defaultStage", d.defaultSplitStage.name)
                put("stages", JsonArray(d.splitStages.map { JsonPrimitive(it.name) }))
                put("reasons", JsonArray(d.failureReasons.map { JsonPrimitive(it.name) }))
            }
            assertEquals(e, values, c["name"].toString())
        }
    }

    @Test
    fun theLoaderFindsOnlyTheChosenBatchAndReadsThePersonalRoundDaysOnce() = runTest {
        val daySettings = """{"id":"00000000-0000-0000-0000-000000000001","updatedAt":"2026-12-17T12:00:00Z","roundDays":["Monday"]}"""
        val memory = TodayStore(wireJson.parseToJsonElement("""{"settings":$daySettings}""").jsonObject)
        val store = object : RecordStore by memory {
            override suspend fun find(key: RecordKey): RawRecord? =
                if (key == RecordKey(memory.space, "propagations", id)) RawRecord.read(memory.space, "propagations", fresh) else null
        }
        val loader = BatchEndSheetLoader(store, memory.space, memory.person, TimeZone.UTC)
        assertNull(loader.load("00000000-0000-0000-0000-000000000999", CollectionRole.Editor, today))
        val data = assertNotNull(loader.load(id, CollectionRole.Editor, today))
        assertEquals(LocalDate(2026, 12, 21), data.reminder.nextRound)
        assertEquals(setOf("settings"), memory.reads)
    }

    @Test
    fun onlyEditorsMayUseTheBatchOutcomeActionsButEveryoneSeesShareAndPrint() {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val d = assertNotNull(data(fresh, role))
            assertEquals(listOf(BatchEndMenu.Share, BatchEndMenu.PrintLabel), d.menu)
            assertTrue(d.unitActions.isEmpty())
        }
        val active = assertNotNull(data(fresh))
        assertEquals(listOf(BatchUnitAction.GiveAway, BatchUnitAction.Split, BatchUnitAction.Failed), active.unitActions)
        assertEquals(listOf(BatchEndMenu.Edit, BatchEndMenu.Share, BatchEndMenu.AddFile, BatchEndMenu.Attention, BatchEndMenu.Verdict,
            BatchEndMenu.OfferSpares, BatchEndMenu.Leaf, BatchEndMenu.PrintLabel, BatchEndMenu.Rest, BatchEndMenu.Delete), active.menu)
        assertEquals(LocalDate(2026,12,1), active.dateMin)
        assertTrue(active.dateFits(today)); assertFalse(active.dateFits(LocalDate(2026, 11, 30)))
        assertTrue(active.dormancyDateFits(LocalDate(2026, 11, 30)))
        assertFalse(active.verdictSaveEnabled(null, false)); assertTrue(active.verdictSaveEnabled(BatchVerdict.Keep, false))
        assertFalse(active.unitSaveEnabled(BatchUnitAction.Split, 1, true))
        assertFalse(active.unitSaveEnabled(BatchUnitAction.Split, 3, false))
    }

    @Test
    fun theLastFieldWinsAndTheGoneBatchHasNoForms() {
        assertNull(data("""{"id":"$id","DELETEDAT":"2026-12-12T00:00:00Z"}"""))
        assertFails { data("""{"id":"$id","InitialCount":"not a count"}""") }
        val onlyOne = assertNotNull(data("""{"id":"$id","initialCount":8,"INITIALCOUNT":"1","TYPE":"corm","stage":"Rooted","DormantSince":"2026-12-11"}"""))
        assertFalse(onlyOne.showUnitCount)
        assertFalse(BatchUnitAction.Split in onlyOne.unitActions)
        assertFalse(BatchEndMenu.Verdict in onlyOne.menu)
        assertTrue(BatchEndMenu.Wake in onlyOne.menu)
        val done = assertNotNull(data("""{"id":"$id","stage":"Done","type":"Corm","Verdict":"Pass","verdictRating":"4","hiddenFromPublicPage":true}"""))
        assertEquals(BatchVerdict.Pass, done.verdict)
        assertTrue(done.canClearVerdict && done.hiddenFromPublicPage)
        assertEquals(4, done.verdictRating)
        assertTrue(BatchEndMenu.Verdict in done.menu && BatchEndMenu.Delete in done.menu)
        assertTrue(done.unitActions.isEmpty())
        assertFalse(BatchEndMenu.Rest in done.menu)
    }

    @Test
    fun aDeferredReminderRetainsItsMonthEvenOutsideTheElevenOfferedMonths() {
        val b = Propagation(id, attention = Attention("Water", today), attentionLater = AttentionLater(today, LooseDate("2028-04")))
        val round = LocalDate(2026,12,21)
        val choices = BatchReminderChoices.forBatch(b,today,round)
        assertEquals(listOf("round") + (1..11).map { "2027-" + it.toString().padStart(2,'0') } + listOf("2028-04","day"),choices.options)
        assertEquals("2028-04",choices.initialChoice)
        assertEquals(LooseDate("2028-04"),choices.from(true,choices.initialChoice,null))
        assertEquals(LooseDate(round.toString()),choices.from(true,"round",null))
        assertFalse(choices.canSave("Water",true,"day",today,false))
        assertTrue(choices.canSave("Water",true,"day",round,false))
        assertFalse(choices.canSave(" ",false,"day",null,false))
        val expired = b.copy(attentionLater = AttentionLater(today, LooseDate(today.toString())))
        assertFalse(BatchReminderChoices.forBatch(expired,today,round).later)
        val stale = b.copy(attention = Attention("New reason",LocalDate(2026,12,17)))
        assertFalse(BatchReminderChoices.forBatch(stale,today,round).later)
    }

    @Test
    fun anUntickedSaleIgnoresThePriceAndTheWriterUsesTheLatestRow() {
        val ctx = WriteContext(space, Instant.parse("2026-12-18T12:00:00Z"), TimeZone.UTC, null) { "00000000-0000-0000-0000-000000000401" }
        val writer = PropagationOutcomes(ctx,CollectionRole.Editor)
        val row = RawRecord.read(space,"propagations",fresh)
        val gift = BatchEndChange.Given(1,"Friend",false,"-0.01",today)
        assertEquals(writer.giveAway(row,1,"Friend",today,null),writer.applyBatchEnd(gift,row))
        assertFails { writer.applyBatchEnd(gift.copy(sold=true),row) }
        val shrunk = RawRecord.read(space,"propagations",fresh.replace("\"initialCount\":3","\"initialCount\":1"))
        val sheet = assertNotNull(data(fresh))
        assertFails { sheet.writes(gift.copy(count=2), shrunk, writer) }
        val other = RawRecord.read(space, "propagations", fresh.replace(id, "00000000-0000-0000-0000-000000000102"))
        assertFails { sheet.writes(gift, other, writer) }
        assertFails { PropagationOutcomes(ctx,CollectionRole.Helper).applyBatchEnd(BatchEndChange.ConfirmedDelete,row) }
    }

    @Test
    fun theResultKeepsTheSplitIdOnlyWhenNoUnitsWereMoved() {
        with(BatchEndRules) {
            assertTrue(afterUnits(BatchUnitAction.Split,BatchEndResult.BeforeWriteFailed,false).keepSplitId)
            val partial = afterUnits(BatchUnitAction.Split,BatchEndResult.HistoryFailed,false)
            assertFalse(partial.keepSplitId); assertTrue(partial.reload)
            assertEquals(BatchEndDestination.NewBatch,afterUnits(BatchUnitAction.Split,BatchEndResult.Saved,false).destination)
            assertEquals(BatchEndDestination.PassOn,afterUnits(BatchUnitAction.GiveAway,BatchEndResult.HistoryFailed,true).destination)
            assertEquals(BatchEndDestination.Close,afterUnits(BatchUnitAction.GiveAway,BatchEndResult.Saved,false).destination)
            assertNull(pickedReason(OutcomeFailure.Mould,OutcomeFailure.Mould))
            assertNull(pickedRating(3,3)); assertEquals(5,pickedRating(null,5))
        }
    }
}
