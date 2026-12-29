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
    private fun session(role:CollectionRole?=null, current:()->Boolean={true})=BreedingSession(store,
        ActiveRecords(login=role?.let{Login("synthetic")},role=role),"en",current,{saves++},clock,TimeZone.UTC)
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
        val firstRoute=BreedingRoute("lotEdit",cross=id(1));val fields=BreedingForms.newLot(s.load(),s.today,id(1),false).fields
        val lot=s.save(SeedRecordKind.Lot,null,id(2),fields,firstRoute,EditAnswers())
        assertEquals(lot,s.save(SeedRecordKind.Lot,null,id(3),fields,firstRoute,EditAnswers()))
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
        val lot=s.save(SeedRecordKind.Lot,null,id(2),theirs,r,EditAnswers())
        val question=runCatching{s.save(SeedRecordKind.Lot,null,id(3),mine,r,EditAnswers(),opened.fields.toString(),opened.derived!!.id,null)}.exceptionOrNull()
        assertTrue(question is app.stikling.core.edits.AskFirst)
        assertEquals("theirs",store.find(RecordKey(s.space,"seedLots",lot))!!.data.word("note"))
    }
}
