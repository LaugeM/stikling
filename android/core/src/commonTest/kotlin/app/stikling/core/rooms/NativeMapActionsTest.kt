package app.stikling.core.rooms

import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class NativeMapActionsTest {
    private fun id(n:Int)="00000000-0000-0000-0000-"+n.toString().padStart(12,'0')
    private val space=MainSpaces.collection
    private var next=900
    private val ctx=WriteContext(space,Instant.parse("2026-03-16T12:00:00Z"),TimeZone.UTC,null){id(++next)}
    private fun record(kind:String,n:Int,body:String)=RawRecord.read(space,kind,"""{"id":"${id(n)}","createdAt":"2025-01-01T10:00:00Z","updatedAt":"2025-01-01T10:00:00Z",$body}""")
    private inner class Store(vararg input:RawRecord):RecordStore by TodayStore(JsonObject(emptyMap())) {
        val records=input.associateBy{it.key}.toMutableMap()
        override suspend fun list(space:RecordSpace,kind:String)=records.values.filter{it.key.space==space&&it.key.kind==kind}
        override suspend fun find(key:RecordKey)=records[key]
        fun apply(writes:List<RecordWrite>){for(w in writes)when(w){is RecordWrite.New->records[w.record.key]=w.record;is RecordWrite.Edit->records[w.key]=records.getValue(w.key).editToSave(w.edits)}}
    }
    private fun room(n:Int=1,out:Boolean=false)=record("places",n,""""name":"Study","outdoors":$out""")
    private fun spot()=record("places",2,""""name":"Shelf","roomId":"${id(1)}" """)
    private fun plant(n:Int=5,where:Int=2)=record("plants",n,""""nickname":"Fern $n","placeId":"${id(where)}","futurePlant":83""")
    private fun cut(n:Int=6,where:Int=2)=record("propagations",n,""""nickname":"Cut","placeId":"${id(where)}","stage":"Started","futureCut":84""")
    private suspend fun Store.book()=RoomMapReader(this,space,TimeZone.UTC).load("en")
    @Test fun listCountsResolveMergesAndSkipFinished(){runTest{
        val store=Store(room(),spot(),record("places",3,""""name":"Old","mergedIntoId":"${id(2)}","deletedAt":"2025-02-01T12:00:00Z" """),
            plant(where=3),cut(),record("propagations",8,""""placeId":"${id(2)}","stage":"Done" """))
        val b=store.book();assertEquals(1,b.rooms.size);assertEquals(listOf(id(5),id(6)),b.itemsIn(id(2)).map{it.id});assertEquals(id(1),b.room(id(3))?.id)
    }}
    @Test fun cuttingShapeUsesLiveContainerNameThenMaterialThenMediumAndHumidityDome(){runTest{
        val store=Store(room(),spot(),
            record("pots",20,""""name":"Glass box","forPropagation":true,"material":"Glass" """),
            record("pots",21,""""name":"Cerise","forPropagation":true,"material":3"""),
            record("propagations",30,""""containerPotId":"${id(20)}","container":"Old jar","medium":"Water" """),
            record("propagations",31,""""container":" cERIse ","medium":"Soil" """),
            record("propagations",32,""""container":"Unknown","medium":"Soil","rootingAids":["HumidityDome"]"""),
            record("propagations",33,""""containerPotId":"${id(25)}","container":"Cerise","medium":"Soil" """))
        val items=store.book().items.associate{it.id to it.shape}
        assertEquals("Box",items[id(30)]);assertEquals("Glass",items[id(31)]);assertEquals("Box",items[id(32)]);assertEquals("Pot",items[id(33)])
    }}
    @Test fun wateringBoundariesOwnLightAndInheritedLamp(){runTest{
        val store=Store(room(),spot(),plant(),cut(),
            record("careLogs",11,""""plantId":"${id(5)}","kind":"Watered","occurredOn":"2026-03-10" """),
            record("propagationCareLogs",12,""""propagationId":"${id(6)}","kind":"ChangedWater","occurredOn":"2026-03-09" """),
            record("placeReadings",13,""""placeId":"${id(1)}","day":"2026-03-15","lux":12000"""),
            record("growLights",14,""""name":"Lamp","placeId":"${id(1)}" """))
        val c=MapColourReader(store,ctx).load(store.book(),id(1),LocalDate.parse("2026-03-16"))
        assertEquals(MapWater.Week,c.water[id(5)]?.group);assertEquals(MapWater.TwoWeeks,c.water[id(6)]?.group);assertTrue(c.water.getValue(id(6)).changed)
        assertEquals(3,c.light[id(1)]?.level);assertNull(c.light[id(2)]?.lux);assertEquals(listOf("Lamp"),c.light[id(2)]?.lamps)
    }}
    @Test fun openPestOnlyNeighboursOnTheSameSpotAndRecentCheck(){runTest{
        val store=Store(room(),spot(),plant(),plant(7),plant(9,1),cut(),record("pestCases",12,""" "scope":"PickedPlants","plantIds":["${id(5)}"],"foundOnPlantIds":["${id(5)}"],"startedOn":"2026-03-10" """))
        suspend fun load()=MapColourReader(store,ctx).load(store.book(),id(1),LocalDate.parse("2026-03-16"))
        val c=load();assertEquals(MapPest.Seen,c.pests[id(5)]?.mark);assertEquals(MapPest.ToCheck,c.pests[id(7)]?.mark)
        assertEquals(MapPest.None,c.pests[id(6)]?.mark);assertEquals(MapPest.None,c.pests[id(9)]?.mark)
        store.apply(RoomMapMoves(store,ctx,CollectionRole.Editor).inspect(id(7),false))
        assertEquals(MapPest.Checked,load().pests[id(7)]?.mark)
    }}
    @Test fun moveAndUndoKeepUnknownFieldsAndHistoryForPlantAndCutting(){runTest{
        for(cutting in listOf(false,true)){
            val store=Store(room(out=true),spot(),room(3),plant(),cut())
            val act=RoomMapMoves(store,ctx,CollectionRole.Editor);val item=store.book().items.first{it.cutting==cutting}
            val (writes,receipt)=act.move(item,id(3),null);assertNotNull(receipt);assertEquals(!cutting,receipt.cameIn);assertNotNull(receipt.entry)
            store.apply(writes);val moved=store.book().items.first{it.id==item.id};assertEquals(id(3),moved.at)
            val (undo,ok)=act.undo(receipt);assertTrue(ok);store.apply(undo);assertEquals(id(2),store.book().items.first{it.id==item.id}.at)
            assertTrue(store.list(space,"timeline").single().isDeleted());val row=store.list(space,if(cutting)"propagations" else "plants").single()
            assertNotNull(row.data[if(cutting)"futureCut" else "futurePlant"])
        }
    }}
    @Test fun bringInTellsAPlantPutInTheRoomSinceApartFromOneItsRowShowedThere(){runTest{
        val store=Store(room(),spot(),room(3),plant(where=3))
        val moves=RoomMapMoves(store,ctx,CollectionRole.Editor)
        // Another editor moved the plant to the room after the row was read at the spot
        assertFailsWith<RoomMapMovedSince>{moves.move(RoomMapItem(id(5),"Fern 5",id(2),false,"Plant"),id(3),null,bringIn=true)}
        // A row that already shows the room has nothing to move, and says nothing
        val (writes,receipt)=moves.move(RoomMapItem(id(5),"Fern 5",id(3),false,"Plant"),id(3),null,bringIn=true)
        assertTrue(writes.isEmpty());assertNull(receipt)
    }}
    @Test fun bringInTakesAPlantOutOfARoomThatWasLeftBehindAndUndoPutsItBack(){runTest{
        val left=record("places",4,""""name":"Old room","leftOn":"2026-03-01" """)
        val store=Store(room(),spot(),room(3),left,plant(where=4))
        val moves=RoomMapMoves(store,ctx,CollectionRole.Editor)
        // Another device put the plant in the room that left behind, while its row still showed the spot
        assertFailsWith<RoomMapMovedSince>{moves.move(RoomMapItem(id(5),"Fern 5",id(2),false,"Plant"),id(3),null,bringIn=true)}
        // One still standing in the room that was left behind can be brought in, but not from the map
        val item=RoomMapItem(id(5),"Fern 5",id(4),false,"Plant")
        assertFailsWith<RoomMapChanged>{moves.move(item,id(3),null)}
        val (writes,receipt)=moves.move(item,id(3),null,bringIn=true);store.apply(writes)
        assertEquals(id(3),store.find(RecordKey(ctx.space,"plants",id(5)))!!.data["placeId"]!!.jsonPrimitive.content)
        val (back,undone)=moves.undo(assertNotNull(receipt));store.apply(back)
        assertTrue(undone)
        assertEquals(id(4),store.find(RecordKey(ctx.space,"plants",id(5)))!!.data["placeId"]!!.jsonPrimitive.content)
    }}
    @Test fun undoRefusesAnotherMoveAndHelperCannotMoveOrArrange(){runTest{
        val store=Store(room(),spot(),room(3),room(4),plant());val item=store.book().items.single()
        for(role in listOf(CollectionRole.Viewer,CollectionRole.Helper))assertFailsWith<IllegalArgumentException>{RoomMapMoves(store,ctx,role).move(item,id(3),null)}
        for(role in listOf(CollectionRole.Viewer,CollectionRole.Helper))assertFailsWith<IllegalArgumentException>{RoomMapMoves(store,ctx,role).inspect(item.id,false)}
        val act=RoomMapMoves(store,ctx,CollectionRole.Editor);val(writes,receipt)=act.move(item,id(3),null);store.apply(writes)
        val(second,_)=act.move(store.book().items.single(),id(4),null);store.apply(second)
        assertFalse(act.undo(receipt!!).second);assertEquals(id(4),store.book().items.single().at)
    }}
    @Test fun returningToTheSameRoomDoesNotReviveAnOldUndo(){runTest{
        for (subject in listOf(plant(), cut())) {
            val store = Store(room(), spot(), room(3), room(4), subject)
            val moves = RoomMapMoves(store, ctx, CollectionRole.Editor)
            suspend fun moveTo(n: Int): RoomMoveReceipt {
                val (writes, receipt) = moves.move(store.book().items.single(), id(n), null)
                store.apply(writes)
                return requireNotNull(receipt)
            }
            val first = moveTo(3)
            moveTo(4)
            val latest = moveTo(3)
            val (writes, ok) = moves.undo(first)
            assertFalse(ok)
            assertTrue(writes.isEmpty())
            assertTrue(moves.undo(latest).second)
        }
    }}
    @Test fun typedDeepSpotUsesOnlyFirstSeparatorAndUndoKeepsExistingSpot(){runTest{
        val existing=record("places",3,""""name":"Reol / Øverst","roomId":"${id(1)}" """)
        val store=Store(room(),spot(),existing,plant())
        val act=RoomMapMoves(store,ctx,CollectionRole.Editor)
        val (writes,receipt)=act.move(store.book().items.single(),null,"Study / Reol / Øverst")
        assertNotNull(receipt);assertEquals(id(3),receipt.to);assertTrue(receipt.created.isEmpty());store.apply(writes)
        val (undo,ok)=act.undo(receipt);assertTrue(ok);store.apply(undo)
        assertEquals(id(2),store.book().items.single().at);assertEquals(existing.json,store.find(existing.key)?.json)
        val (next,created)=act.move(store.book().items.single(),null,"Study / Reol / Nederst")
        assertNotNull(created);assertEquals(1,created.created.size);store.apply(next)
        assertEquals("Reol / Nederst",store.book().place(created.to)?.name)
        val (remove,moved)=act.undo(created);assertTrue(moved);store.apply(remove)
        assertEquals(id(2),store.book().items.single().at);assertNull(store.book().place(created.to))
        assertEquals(existing.json,store.find(existing.key)?.json)
    }}
    @Test fun undoCannotReturnToAnOriginMergedIntoTheDestination() = runTest {
        val store = Store(room(), spot(), room(3), plant(where = 1))
        val moves = RoomMapMoves(store, ctx, CollectionRole.Editor)
        val (writes, receipt) = moves.move(store.book().items.single(), id(3), null)
        store.apply(writes)
        val old = record("places", 1, """"name":"Study","mergedIntoId":"${id(3)}","deletedAt":"2026-03-16T12:01:00Z" """)
        store.records[old.key] = old
        val (undo, ok) = moves.undo(requireNotNull(receipt))
        assertFalse(ok)
        assertTrue(undo.isEmpty())
    }

    @Test fun undoKeepsMergeTargetsAndSpotsInheritedThroughAMerge() = runTest {
        for (destination in listOf("Attic", "Attic / Bench")) {
            val store = Store(room(), spot(), plant())
            val moves = RoomMapMoves(store, ctx, CollectionRole.Editor)
            val (writes, receipt) = moves.move(store.book().items.single(), null, destination)
            store.apply(writes)
            assertNotNull(receipt)
            val parent = receipt.created.keys.first()
            val old = record("places", 40, """"name":"Old","mergedIntoId":"${receipt.to}","deletedAt":"2026-03-16T12:01:00Z" """)
            store.records[old.key] = old
            if (destination == "Attic") {
                val inherited = record("places", 41, """"name":"Shelf","roomId":"${id(40)}" """)
                store.records[inherited.key] = inherited
            }
            val (undo, ok) = moves.undo(receipt)
            assertTrue(ok)
            store.apply(undo)
            assertEquals(id(2), store.book().items.single().at)
            assertNotNull(store.book().place(parent))
            assertNotNull(store.book().place(receipt.to))
            if (destination == "Attic") assertNotNull(store.book().place(id(41)))
        }
    }

    @Test fun newRoomAndSpotRemovedOnlyIfStillEmptyAndUnchanged(){runTest{
        val store=Store(room(),spot(),plant());val act=RoomMapMoves(store,ctx,CollectionRole.Editor)
        val (writes,receipt)=act.move(store.book().items.single(),null,"Attic / Bench");store.apply(writes);assertNotNull(receipt);assertEquals(2,receipt.created.size)
        val target=store.find(RecordKey(space,"places",receipt.to))!!
        store.records[target.key]=target.editToSave(target.data.setEdits("name",JsonPrimitive("Renamed on tablet")))
        val(undo,ok)=act.undo(receipt);assertTrue(ok);store.apply(undo)
        assertEquals("Renamed on tablet",store.find(target.key)!!.data.webField("name")!!.jsonPrimitive.content);assertFalse(store.find(target.key)!!.isDeleted())
    }}
}
