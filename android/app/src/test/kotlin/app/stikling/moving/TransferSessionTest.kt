package app.stikling.moving

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.compare.allowedCover
import app.stikling.compare.readFriendResponse
import app.stikling.core.compare.CompareSpare
import app.stikling.core.imports.*
import app.stikling.core.moving.*
import app.stikling.core.names.PlantDictionary
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.imports.*
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TransferSessionTest {
    private val store=MemoryRecordStore()
    private var allow=true
    private var notified=0
    private val dst=MainSpaces.collection
    private val roomId="12345678-1000-4000-8000-000000000001"
    private val plantId="12345678-1000-4000-8000-000000000002"
    private fun session(role:CollectionRole?=null)=TransferSession(store,if(role==null)ActiveRecords() else ActiveRecords(login=Login("synthetic"),role=role),
        "en",PlantDictionary.Empty,{allow},{notified++})
    private fun rec(type:String,id:String,vararg fields:Pair<String,String>)=RawRecord.read(dst,type,buildJsonObject {
        put("id",id);fields.forEach{put(it.first,it.second)}
    }.toString())
    @Test fun changingAPlantWhileTheMoveIsOpenDoesNotOverwriteIt()=runBlocking{
        val s=session();val room=rec("places",roomId,"name" to "Shelf")
        val plant=rec("plants",plantId,"nickname" to "First","placeId" to roomId)
        store.saveLocal(listOf(room,plant));val opened=s.moveRead()
        val form=MovingDayForm.start(opened.page)
        val edited=rec("plants",plantId,"nickname" to "Second","placeId" to roomId,"futureExtension" to "kept")
        store.saveLocal(listOf(edited))
        assertTrue(runCatching{s.commitMove(opened.stamp,form)}.isFailure)
        assertEquals(edited,store.find(edited.key));assertEquals(0,notified)
    }
    @Test fun switchedCollectionIsCheckedAgainInWriteLock()=runBlocking{
        val s=session();store.saveLocal(listOf(rec("places",roomId,"name" to "Shelf")))
        val opened=s.moveRead();allow=false
        assertTrue(runCatching{s.commitMove(opened.stamp,MovingDayForm.start(opened.page))}.isFailure);assertEquals(0,notified)
    }
    @Test fun readersCannotOpenImportButCanCompare()=runBlocking{
        for(role in listOf(CollectionRole.Helper,CollectionRole.Viewer)){val s=session(role)
            assertTrue(runCatching{s.importing(ImportKind.Plants)}.isFailure)
            assertTrue(runCatching{s.moving()}.isFailure);assertFalse(s.comparing().mayEdit)}
    }
    @Test fun sameRowsCannotBeImportedAgainAndUndoKeepsNewerEdits()=runBlocking{
        val s=session();val kind=ImportKind.Plants;val sheet=ImportSheet.read("Name\nSynthetic Coleus")
        val data=s.importing(kind);val order=DateOrder.DayFirst;val matches=ImportColumns.suggest(kind,sheet,emptyList(),order,LocalDate(2026,1,1),false)
        val selected=s.preview(data,sheet,matches,order)
        val done=s.add(kind,sheet,matches,order,selected){}
        assertEquals(1,done.added.size)
        assertTrue(runCatching{s.add(kind,sheet,matches,order,selected){}}.isFailure)
        val saved=done.records.single { it.key.kind=="plants" }
        val newer=RawRecord.read(dst,"plants",JsonObject(saved.data+("nickname" to JsonPrimitive("Newer"))).toString())
        store.saveLocal(listOf(newer))
        assertTrue(runCatching{s.undo(done)}.isFailure);assertEquals(newer,store.find(newer.key));assertEquals(1,notified)
    }
    @Test fun publicPageReadsOnlyPublicFieldsAndRejectsUnsafeContact(){
        val text="""{"list":{"title":"Friend","plants":[{"name":"Ficus","genus":"Ficus","type":"Plant","spare":"UpForSwap","privateNoise":"ignored"}],"wishes":[],"wishlistShared":true,"swapContact":"file:///bad","unreadLines":["?"]}}"""
        val result=readFriendResponse(text)
        assertEquals("Friend",result.title);assertNull(result.contact);assertEquals(CompareSpare.UpForSwap,result.plants.single().spare)
        assertEquals(listOf("?"),result.unread)
    }
    @Test fun thumbnailsCanOnlyUseTheSamePublicPageAndId(){
        val id="10000000-0000-4000-8000-000000000001"
        val good="https://share.stikling.app/@aloe/photos/"+id+"/thumb"
        assertEquals(good,allowedCover("@aloe",id,good))
        assertNull(allowedCover("@other",id,good))
        assertNull(allowedCover("@aloe",id,good.replace("share.stikling.app","example.invalid")))
        assertNull(allowedCover("@aloe",id,good+"?redirect=x"))
    }

    @Test fun restoredImportAndUndoRetainCountsAndCannotRemoveRenamedRoom()=runBlocking{
        val s=session();val kind=ImportKind.Plants
        val sheet=ImportSheet.read("Name;Room\nSynthetic Ficus;Bench\nSynthetic Mint;Bench")
        val data=s.importing(kind);val order=DateOrder.DayFirst
        val matches=ImportColumns.suggest(kind,sheet,emptyList(),order,LocalDate(2026,1,1),false)
        val done=s.add(kind,sheet,matches,order,s.preview(data,sheet,matches,order)){}
        val room=done.records.single{it.key.kind=="places"}
        val newer=room.edit(listOf(JsonEdit.Set(listOf(JsonStep.Field("name")),JsonPrimitive("Renamed elsewhere"))))
        store.saveLocal(listOf(newer))
        val recovered=ImportJournal.decode(dst,ImportJournal(done,ImportPhase.Imported).encode())
        assertEquals(2,recovered.receipt.added.size)
        assertEquals(ImportRecovery.Imported to false,s.restoreImport(recovered))
        assertTrue(runCatching{s.undo(recovered.receipt)}.isFailure)
        assertEquals(newer,store.find(room.key))
        assertEquals(2,store.list(dst,"plants").size)
        assertEquals(1,notified)
        store.saveLocal(listOf(room))
        val reversed=s.undo(done)
        val interrupted=ImportJournal.decode(dst,ImportJournal(done,ImportPhase.Undoing,reversed).encode())
        assertEquals(2,interrupted.receipt.added.size)
        assertEquals(ImportRecovery.Undone to false,s.restoreImport(interrupted))
        val finished=ImportJournal.decode(dst,ImportJournal(done,ImportPhase.Undone).encode())
        assertEquals(2,finished.receipt.added.size)
        assertEquals(ImportRecovery.Undone to false,s.restoreImport(finished))
        assertEquals(2,notified)
    }
}
