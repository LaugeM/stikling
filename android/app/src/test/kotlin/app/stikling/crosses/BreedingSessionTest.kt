package app.stikling.crosses

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.crosses.*
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditQuestion
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.time.Clock
import kotlin.time.Instant
import org.junit.Assert.*
import org.junit.Test

class BreedingSessionTest {
    private val store=MemoryRecordStore()
    private val t=Instant.parse("2026-12-29T11:00:00Z")
    private val clock=object:Clock {override fun now()=t}
    private fun id(n:Int)="a0000000-0000-4000-8000-"+n.toString().padStart(12,'0')
    private var saves=0
    private fun session(role:CollectionRole?=null, language:String="en", current:()->Boolean={true})=BreedingSession(store,
        ActiveRecords(login=role?.let{Login("synthetic")},role=role),language,current,{saves++},clock,TimeZone.UTC)
    private val cross=buildJsonObject{put("podParentName","North");put("pollenParentName","South");put("pollinatedOn","2026-12-27")}
    private val route=BreedingRoute("crossEdit")
    @Test fun rapidTapAndRetryOnRecreationHaveOneRecordOneSyncSignal() = runBlocking {
        val s=session();val jobs=(1..2).map{async { s.save(SeedRecordKind.Cross,null,id(1),cross,route,EditAnswers()) }}
        assertEquals(listOf(id(1),id(1)),jobs.awaitAll());assertEquals(1,saves)
        val rows=store.list(s.space,"crosses");assertEquals(1,rows.size);assertTrue(store.isPending(rows.single().key))
        val restored=session();assertEquals(id(1),restored.save(SeedRecordKind.Cross,null,id(1),cross,route,EditAnswers()))
        assertEquals(1,saves)
    }
    @Test fun staleQuickOutcomeAndOldConfirmationCannotTouchNewerRemoteEdit()=runBlocking<Unit>{
        val s=session();s.save(SeedRecordKind.Cross,null,id(1),cross,route,EditAnswers());val open=s.load().crosses.single()
        s.outcome(open.raw,true)
        assertTrue(runCatching { s.outcome(open.raw,false) }.exceptionOrNull() is RowGone)
        assertTrue(runCatching { s.remove(SeedRecordKind.Cross,open.raw) }.exceptionOrNull() is RowGone)
        assertEquals("Took",s.load().crosses.single().outcome);assertEquals(2,saves)
    }
    @Test fun closingTheCollectionBeforeAWriteLeavesTheQueueUnchanged()=runBlocking<Unit>{
        var active=true;val s=session{active};assertTrue(s.load().mayEdit);active=false
        assertTrue(runCatching{s.save(SeedRecordKind.Cross,null,id(1),cross,route,EditAnswers())}.isFailure)
        assertTrue(store.list(s.space,"crosses").isEmpty());assertEquals(0,saves)
    }
    @Test fun helperAndViewerCanReadButCannotSave()=runBlocking<Unit>{
        for(role in listOf(CollectionRole.Helper,CollectionRole.Viewer)){val s=session(role)
            assertFalse(s.load().mayEdit)
            assertTrue(runCatching{s.save(SeedRecordKind.Cross,null,id(1),cross,route,EditAnswers())}.isFailure)}
        assertEquals(0,saves)
    }
    @Test fun firstLotIsIdempotentAnotherLotIsDistinctAndTestRetryDoesNotDuplicate()=runBlocking<Unit>{
        val s=session();s.save(SeedRecordKind.Cross,null,id(1),cross,route,EditAnswers())
        val firstRoute=BreedingRoute("lotEdit",cross=id(1));val start=BreedingForms.newLot(s.load(),s.today,id(1),false)
        val fields=start.fields
        suspend fun first(token: String) = s.save(SeedRecordKind.Lot,null,token,fields,firstRoute,EditAnswers(),
            fields.toString(), start.derived!!.id, BreedingEditRules.previousLotJson(start))
        val lot=first(id(2))
        assertEquals(start.derived!!.id, lot)
        assertEquals(lot,first(id(3)))
        val other=s.save(SeedRecordKind.Lot,null,id(4),fields,firstRoute.copy(another=true),EditAnswers())
        assertNotEquals(lot,other)
        repeat(2){s.test(lot,id(5),s.today,12,9,"synthetic")}
        assertEquals(1,store.list(s.space,"germinationTests").size)
        assertEquals(75,BreedingForms.testPercent(s.load().lots.first{it.raw.key.id==lot}.tests.single()))
    }
    @Test fun aDisputedFirstLotNeedsOneExplicitRestoreAndKeepsUnknownFields() = runBlocking<Unit> {
        val s = session()
        s.save(SeedRecordKind.Cross, null, id(1), cross, route, EditAnswers())
        val lotRoute = BreedingRoute("lotEdit", cross = id(1))
        val lotId = BreedingForms.newLot(s.load(), s.today, id(1), false).derived!!.id
        val gone = RawRecord.read(s.space, "seedLots",
            """{"id":"$lotId","crossId":"${id(1)}","deletedAt":"2026-12-30T00:00:00Z","DeletedAt":null,"future":7}""")
        store.saveLocal(listOf(gone))
        val start = BreedingForms.newLot(s.load(), s.today, id(1), false)
        val fields = JsonObject(start.fields + ("note" to JsonPrimitive("New sowing")))
        suspend fun submit(answers: EditAnswers) = s.save(SeedRecordKind.Lot, null, id(2), fields, lotRoute,
            answers, start.fields.toString(), start.derived!!.id, BreedingEditRules.previousLotJson(start))
        val question = runCatching { submit(EditAnswers()) }.exceptionOrNull() as AskFirst
        assertEquals(EditQuestion.Deleted, question.question)
        assertEquals(gone.json, store.find(gone.key)!!.json)
        assertEquals(lotId, submit(EditAnswers(bringBack = true)))
        val saved = s.load().lots.single().raw.data
        assertEquals(JsonNull, saved["deletedAt"])
        assertEquals(JsonNull, saved["DeletedAt"])
        assertEquals(JsonPrimitive(7), saved["future"])
        assertEquals("New sowing", saved.word("note"))
    }
    @Test fun anIndependentDeviceCreatingTheFirstLotCannotSwallowTheOpenDraft()=runBlocking<Unit>{
        val s=session();s.save(SeedRecordKind.Cross,null,id(1),cross,route,EditAnswers())
        val r=BreedingRoute("lotEdit",cross=id(1));val opened=BreedingForms.newLot(s.load(),s.today,id(1),false)
        val mine=JsonObject(opened.fields+("note" to JsonPrimitive("mine")))
        val theirs=JsonObject(opened.fields+("note" to JsonPrimitive("theirs")))
        val lot=s.save(SeedRecordKind.Lot,null,id(2),theirs,r,EditAnswers(),opened.fields.toString(),opened.derived!!.id)
        val question=runCatching{s.save(SeedRecordKind.Lot,null,id(3),mine,r,EditAnswers(),opened.fields.toString(),opened.derived!!.id,null)}.exceptionOrNull()
        assertTrue(question is app.stikling.core.edits.AskFirst)
        assertEquals("theirs",store.find(RecordKey(s.space,"seedLots",lot))!!.data.word("note"))
    }

    @Test fun aMissingCrossThatArrivesWithItsFirstLotCannotTakeAnOpenOrdinaryDraft() = runBlocking<Unit> {
        val s = session()
        val r = BreedingRoute("lotEdit", cross = id(1))
        val opened = BreedingForms.newLot(s.load(), s.today, r.cross, false)
        assertNull(opened.derived)
        val mine = JsonObject(opened.fields + mapOf("source" to JsonPrimitive("Imaginary stand"), "note" to JsonPrimitive("Keep my draft")))
        s.save(SeedRecordKind.Cross, null, id(1), cross, route, EditAnswers())
        val remote = BreedingForms.newLot(s.load(), s.today, r.cross, false)
        val first = s.save(SeedRecordKind.Lot, null, id(2), JsonObject(remote.fields + ("note" to JsonPrimitive("First"))),
            r, EditAnswers(), remote.fields.toString(), remote.derived!!.id)
        assertNotNull(BreedingForms.newLot(s.load(), s.today, r.cross, false).redirect)
        val own = s.save(SeedRecordKind.Lot, null, id(3), mine, r, EditAnswers(), opened.fields.toString())
        assertEquals(id(3), own)
        assertNotEquals(first, own)
        assertEquals("First", store.find(RecordKey(s.space, "seedLots", first))!!.data.word("note"))
        val row = store.find(RecordKey(s.space, "seedLots", own))!!.data
        assertEquals("Keep my draft", row.word("note")); assertEquals("Imaginary stand", row.word("source"))
        assertNull(row.word("crossId"))
    }

    @Test fun aResumedNewFormAsksBeforeRestoringEvenAStrippedDeletion() = runBlocking<Unit> {
        val s = session()
        val drafts = listOf(
            Triple(SeedRecordKind.Cross, cross, route),
            Triple(SeedRecordKind.Lot, buildJsonObject { put("genus", "Trialia") }, BreedingRoute("lotEdit")),
            Triple(SeedRecordKind.Pollen, buildJsonObject { put("fromName", "Trial North"); put("collectedOn", "2026-12-27") }, BreedingRoute("pollenEdit")),
        )
        var n = 40
        for ((kind, fields, r) in drafts) for (stripped in listOf(false, true)) {
            val token = id(n++)
            val draft = JsonObject(fields + ("note" to JsonPrimitive("Keep the form")))
            suspend fun submit(a: EditAnswers) = s.save(kind, null, token, draft, r, a)
            submit(EditAnswers())
            val key = RecordKey(s.space, kind.wire, token)
            val old = store.find(key)!!
            val gone = RawRecord.read(s.space, kind.wire, buildJsonObject {
                if (!stripped) { old.data.forEach { (k, v) -> put(k, v) }; put("futureExtension", 7) }
                put("id", token); put("createdAt", "2026-01-01T00:00:00Z")
                put("updatedAt", "2026-12-30T09:00:00Z"); put("deletedAt", "2026-12-30T09:00:00Z")
            }.toString())
            store.saveLocal(listOf(gone))
            val priorSignals = saves
            val asked = runCatching { submit(EditAnswers()) }.exceptionOrNull() as AskFirst
            assertEquals(EditQuestion.Deleted, asked.question); assertEquals(gone.json, store.find(key)!!.json)
            assertEquals(priorSignals, saves)
            assertEquals(token, submit(EditAnswers(bringBack = true)))
            val result = store.find(key)!!
            assertTrue(result.isLiveForLinks()); assertEquals("Keep the form", result.data.word("note"))
            assertEquals("2026-01-01T00:00:00Z", result.data.word("createdAt"))
            if (!stripped) assertEquals(JsonPrimitive(7), result.data["futureExtension"])
            assertEquals(priorSignals + 1, saves)
        }
    }

    @Test fun anotherLotKeepsItsOwnOpeningAmountOnSaveAndRetry() = runBlocking<Unit> {
        val s = session(language = "da")
        val kinds = listOf("1.125" to "1,125", "1e2" to "100")
        for ((index, item) in kinds.withIndex()) {
            val (raw, shown) = item
            val parentId = id(80 + index)
            s.save(SeedRecordKind.Cross, null, parentId, cross, route, EditAnswers())
            val firstId = BreedingForms.newLot(s.load(), s.today, parentId, false).derived!!.id
            val first = RawRecord.read(s.space, "seedLots",
                """{"id":"$firstId","crossId":"$parentId","amount":"$raw","amountUnit":"Seeds","future":7}""")
            store.saveLocal(listOf(first))
            val another = BreedingForms.newLot(s.load(), s.today, parentId, true)
            assertNull(another.derived); assertNull(another.redirect)
            assertEquals(shown, BreedingForms.displayedAmount(another.fields, "amount", s.language))
            val token = id(90 + index)
            suspend fun submit(changes: JsonObject) = s.save(SeedRecordKind.Lot, null, token, changes,
                BreedingRoute("lotEdit", cross = parentId, another = true), EditAnswers(), another.fields.toString())
            val rejected = runCatching { submit(JsonObject(another.fields + ("amount" to JsonPrimitive("12.000")))) }.exceptionOrNull()
            assertEquals(listOf("amount_grouped"), (rejected as InvalidBreedingFields).keys)
            val key = RecordKey(s.space, "seedLots", token)
            assertNull(store.find(key))
            assertEquals(token, submit(another.fields))
            val created = store.find(key)!!
            assertEquals(shown, BreedingForms.displayedAmount(created.data, "amount", s.language))
            val signals = saves
            assertEquals(token, submit(another.fields))
            assertEquals(signals, saves); assertEquals(created.json, store.find(key)!!.json)
            assertEquals(first.json, store.find(first.key)!!.json)
        }
    }
}
