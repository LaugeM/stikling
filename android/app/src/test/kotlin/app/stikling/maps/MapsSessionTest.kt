package app.stikling.maps

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.*
import app.stikling.core.rooms.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

internal fun mid(n:Int)="adda0000-0000-0000-0000-"+n.toString().padStart(12,'0')
internal val mapClock=object:Clock {override fun now()=Instant.parse("2026-12-29T11:00:00Z")}
internal fun mapRoom(n:Int,name:String="Room "+n,width:Int=4,space:RecordSpace=MainSpaces.collection)=RawRecord.read(space,"places",
    """{"id":"${mid(n)}","name":"$name","updatedAt":"2026-12-24T11:00:00Z","future":42,"map":{"width":$width,"depth":3,"futureMap":8}}""")
private class MapFaults(val memory:MemoryRecordStore):RecordStore by memory {
    var fail=false; var lose=false; var writes=0; var atLock:()->Unit={}
    override suspend fun <T> withPullLock(block:suspend ()->T):T=memory.withPullLock{atLock();block()}
    override suspend fun saveLocal(records:List<RawRecord>){if(fail)error("Before commit"); memory.saveLocal(records); writes++; if(lose)error("After commit")}
}
class MapsSessionTest {
    private val memory=MemoryRecordStore()
    private val store=MapFaults(memory)
    private var current=true
    private var signals=0
    private fun session(owner:ActiveRecords=ActiveRecords())=MapsSession(store,owner,"en",{current},{signals++},false,TimeZone.UTC,mapClock)
    private suspend fun draft(s:MapsSession):MapForm{val b=s.book();return MapForm.home(b).move(mid(1),RoomMove.Turn)}
    private suspend fun seed()=memory.saveLocal(listOf(mapRoom(1),mapRoom(2)))

    /** Same two rooms, edit round-trip and save as the large-text screen. This
     * resolves layout/order independently of how the buttons happen to be drawn. */
    @Test fun movingAndTurningTheFirstRoomSurvivesDraftRoundTripAndOnlySaveWrites()=runBlocking {
        memory.saveLocal(listOf(mapRoom(1, "Hall"), mapRoom(2, "Studio")))
        val s = session()
        val book = s.book()
        val hall = mid(1)
        val studio = mid(2)
        assertEquals(listOf(RoomPosition(hall, 0, 0, 0), RoomPosition(studio, 1, 0, 0)), book.home().map { it.at })
        val moved = MapForm.home(book).move(hall, RoomMove.Closer)
        val turned = Json.decodeFromString<MapForm>(Json.encodeToString(moved.move(hall, RoomMove.Turn))).withBook(book)
        val expected = listOf(RoomPosition(studio, 0, 0, 0), RoomPosition(hall, 0, 1, 1))
        assertEquals(expected, book.home(turned.positions()).map { it.at })
        assertTrue(turned.dirty)
        assertEquals(0, store.writes)
        assertEquals(book, s.book())
        s.save(turned, emptyMap())
        assertEquals(expected, s.book().home().map { it.at })
        assertEquals(1, store.writes)
        assertEquals(1, signals)
    }

    @Test fun failedTransactionAndRetryUseOneAtomicWriteAndOneSignal()=runBlocking{
        seed();val s=session();val f=draft(s);val before=memory.list(MainSpaces.collection,"places").map{it.json}
        store.fail=true;assertTrue(runCatching{s.save(f,emptyMap())}.isFailure);assertEquals(before,memory.list(MainSpaces.collection,"places").map{it.json});assertEquals(0,signals)
        store.fail=false;s.save(f,emptyMap());s.save(f,emptyMap());assertEquals(1,store.writes);assertEquals(1,signals)
    }
    @Test fun aLostAcknowledgementFindsTheWholeLayoutAndDoesNotSaveAgain()=runBlocking{
        seed();val s=session();val f=draft(s);store.lose=true;s.save(f,emptyMap());s.save(f,emptyMap())
        assertEquals(1,store.writes);assertEquals(1,signals);assertEquals(1,s.book().place(mid(1))!!.stored["homeTurn"]!!.jsonPrimitive.int)
    }
    @Test fun switchingBeforeThePullLockAndHelperOrViewerCannotCommit()=runBlocking{
        seed();val s=session();val f=draft(s);store.atLock={current=false};assertTrue(runCatching{s.save(f,emptyMap())}.isFailure)
        store.atLock={};current=true
        for(role in listOf(CollectionRole.Helper,CollectionRole.Viewer)){val owner=ActiveRecords(Login("synthetic"),mid(10),mid(11),role);assertTrue(runCatching{session(owner).save(f,emptyMap())}.isFailure)}
        assertEquals(0,signals);assertEquals(0,store.writes)
    }
    @Test fun matchingConflictAnswerCanKeepNewerWithoutDroppingOtherFields()=runBlocking{
        seed();val s=session();val b=s.book();val room=b.place(mid(1))!!
        val f=MapForm.room(b,room).replace(room.id,mapOf("width" to JsonPrimitive(7.0),"depth" to JsonPrimitive(5.0)))
        val latest=mapRoom(1,width=6);memory.saveLocal(listOf(latest))
        val q=runCatching{s.save(f,emptyMap())}.exceptionOrNull() as MapQuestion;assertEquals(room.id,q.id)
        assertEquals(0,signals);assertEquals(latest.json,memory.find(latest.key)!!.json)
        val conflict=(q.question as EditQuestion.Newer).conflicts.single()
        s.save(f,mapOf(room.id to EditAnswers().pick(conflict,EditChoice.Newer)))
        val final=memory.find(latest.key)!!.data;val map=final.webField("map")!!.jsonObject
        assertEquals(6.0,map.webField("width")!!.jsonPrimitive.double,0.0);assertEquals(5.0,map.webField("depth")!!.jsonPrimitive.double,0.0)
        assertEquals(8,map["futureMap"]!!.jsonPrimitive.int);assertEquals(42,final["future"]!!.jsonPrimitive.int)
    }
    @Test fun savedDraftRoundTripsBetweenProcessesAndCannotReviveARoomThatLeft()=runBlocking{
        seed();val s=session();val b=s.book();val origin=b.rooms.first();val f=MapForm.room(b,origin).replace(origin.id,mapOf("height" to JsonPrimitive(3.0)))
        val reopened=Json.decodeFromString<MapForm>(Json.encodeToString(f));assertEquals(f,reopened)
        val row=memory.find(RecordKey(MainSpaces.collection,"places",origin.id))!!
        memory.saveLocal(listOf(RawRecord.read(row.key.space,row.key.kind,JsonObject(row.data+("leftOn" to JsonPrimitive("2026-12-25"))).toString())))
        assertTrue(runCatching{s.save(reopened,emptyMap())}.exceptionOrNull() is RoomMapChanged);assertEquals(0,signals)
    }

    private suspend fun seedSubject(){
        seed()
        memory.saveLocal(listOf(RawRecord.read(MainSpaces.collection,"plants",
            """{"id":"${mid(9)}","nickname":"Fern","placeId":"${mid(1)}","updatedAt":"2026-12-24T11:00:00Z"}""")))
    }
    @Test fun inspectionOfAPlantThatWentBackOutsideWritesNothing()=runBlocking{
        seedSubject()
        val patio=RawRecord.read(MainSpaces.collection,"places",
            """{"id":"${mid(3)}","name":"Patio","outdoors":true,"updatedAt":"2026-12-24T11:00:00Z"}""")
        memory.saveLocal(listOf(patio))
        val row=memory.find(RecordKey(MainSpaces.collection,"plants",mid(9)))!!
        memory.saveLocal(listOf(RawRecord.read(row.key.space,row.key.kind,
            JsonObject(row.data+("placeId" to JsonPrimitive(mid(3)))).toString())))
        val s=session()
        // The answer is refused because the plant is no longer indoors, so nothing is written
        assertEquals(0,s.inspect(mid(9),false))
        assertEquals(0,s.inspect(mid(9),true))
        assertTrue(memory.list(MainSpaces.collection,"pestTreatments").isEmpty());assertEquals(0,signals)
    }
    @Test fun inspectionFailureBeforeCommitAndLostReceiptDoNotDoubleLog()=runBlocking{
        seedSubject();val s=session();store.fail=true
        assertTrue(runCatching{s.inspect(mid(9),false)}.isFailure)
        assertTrue(memory.list(MainSpaces.collection,"pestTreatments").isEmpty());assertEquals(0,signals)
        store.fail=false;store.lose=true;s.inspect(mid(9),false)
        assertEquals(1,memory.list(MainSpaces.collection,"pestTreatments").size)
        assertEquals(1,signals);assertEquals(1,store.writes)
    }
    @Test fun moveFailureBeforeCommitAndLostReceiptKeepOriginalUndo()=runBlocking{
        seedSubject();val s=session();val item=s.book().items.single()
        store.fail=true;assertTrue(runCatching{s.move(item,mid(2),null)}.isFailure)
        assertEquals(mid(1),s.book().items.single().at);assertTrue(memory.list(MainSpaces.collection,"timeline").isEmpty())
        store.fail=false;store.lose=true;val receipt=s.move(item,mid(2),null)!!
        assertEquals(mid(1),receipt.from);assertEquals(mid(2),receipt.to);assertNotNull(receipt.entry)
        assertEquals(mid(2),s.book().items.single().at);assertEquals(1,signals);assertEquals(1,store.writes)
        assertEquals(1,memory.list(MainSpaces.collection,"timeline").size)
        store.lose=false;store.fail=true;assertTrue(runCatching{s.undo(receipt)}.isFailure);assertEquals(mid(2),s.book().items.single().at)
        store.fail=false;store.lose=true;assertTrue(s.undo(receipt))
        assertEquals(mid(1),s.book().items.single().at)
        assertTrue(memory.list(MainSpaces.collection,"timeline").single().isDeleted());assertEquals(2,signals);assertEquals(2,store.writes)
        assertFalse(s.undo(receipt));assertEquals(2,signals)
    }
    @Test fun twoIndependentDimensionConflictsKeepOppositeAnswers()=runBlocking{
        seed();val s=session();val book=s.book();val room=book.place(mid(1))!!
        val f=MapForm.room(book,room).replace(room.id,mapOf("width" to JsonPrimitive(7.0),"depth" to JsonPrimitive(7.0)))
        val old=mapRoom(1,width=5);val map=old.data.webField("map")!!.jsonObject
        val latest=RawRecord.read(old.key.space,old.key.kind,JsonObject(old.data+("map" to JsonObject(map+("depth" to JsonPrimitive(5.0))))).toString())
        memory.saveLocal(listOf(latest))
        val q=runCatching{s.save(f,emptyMap())}.exceptionOrNull() as MapQuestion
        val conflicts=(q.question as EditQuestion.Newer).conflicts.associateBy{it.unit.fields.single()}
        assertEquals(setOf("width","depth"),conflicts.keys)
        val answers=EditAnswers().pick(conflicts.getValue("width"),EditChoice.Mine).pick(conflicts.getValue("depth"),EditChoice.Newer)
        s.save(f,mapOf(room.id to answers))
        val final=s.book().place(room.id)!!.stored
        assertEquals(7.0,final["width"]!!.jsonPrimitive.double,0.0);assertEquals(5.0,final["depth"]!!.jsonPrimitive.double,0.0)
    }
    @Test fun emptyHomeAddRoomNeedsEditPermissionAndDatesFollowPersonalSetting()=runBlocking{
        val visitor=Login("synthetic")
        assertTrue(canAddMapRoom(ActiveRecords()))
        for(role in CollectionRole.entries){
            assertEquals(role==CollectionRole.Editor,canAddMapRoom(ActiveRecords(visitor,mid(10),mid(11),role)))
        }
        val a=ActiveRecords()
        memory.saveLocal(listOf(RawRecord.read(a.person,"settings","""{"id":"${mid(20)}","dates":"MonthFirst","updatedAt":"2026-12-25T01:00:00Z"}""")))
        val order=memory.mapDateOrder(a,TimeZone.UTC)
        assertEquals(MapDateOrder.MonthFirst,order)
        assertEquals("Dec 29, 2026",mapDate("2026-12-29","en",order))
        assertEquals("dec. 29, 2026",mapDate("2026-12-29","da",order))
        assertEquals("2026-12-29",mapDate("2026-12-29","da",MapDateOrder.YearFirst))
        assertEquals("29 Dec 2026",mapDate("2026-12-29","en",MapDateOrder.DayFirst))
    }
}
