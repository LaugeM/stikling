package app.stikling.core.rooms

import app.stikling.core.edits.*
import app.stikling.core.storage.*
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** Synthetic examples: HomeMapTests.cs / RoomMapTests.cs and RoomService.SaveMapAsync, SaveHomeAsync. */
class NativeMapTest {
    private val a="00000000-0000-0000-0000-000000000001"
    private val b="00000000-0000-0000-0000-000000000002"
    private val c="00000000-0000-0000-0000-000000000003"
    private val space=RecordSpace(RecordOwner.Collection,a)
    private val ctx=WriteContext(space,Instant.parse("2026-01-02T00:00:00Z"),TimeZone.UTC,null){error("No new IDs")}
    private fun obj(s:String)=Json.parseToJsonElement(s).jsonObject
    private fun p(id:String, map:String="{}", parent:String?=null, left:Boolean=false)=MapPlace(id,id,false,parent,left,obj(map))
    private fun book(vararg ps:MapPlace)=MapBook(ps.filter{it.parent==null},ps.filter{it.parent!=null},emptyList(),emptyMap())
    private fun row(id:String, map:String)=RawRecord.read(space,"places","""{"id":"$id","updatedAt":"2025-01-01T00:00:00Z","map":$map,"future":17}""")
    @Test fun nullMapDefaultsAndSpotWords(){val scene=MapGeometry.draw(obj("{}"),listOf(SpotInput(a,"Højbed ved vinduet",0,obj("{}"))));assertTrue(scene.guessed);assertEquals(4.2,scene.w);assertEquals(Furniture.RaisedBed,scene.spots.single().kind);assertEquals(MapSide.Back,scene.spots.single().side)}
    @Test fun shrinksCrowdedRoomAndKeepsMeasuredSpot(){val inputs=(1..30).map{SpotInput(it.toString(),"Desk",1,if(it==1)obj("""{"kind":"Table","wall":"Right","y":0.2,"width":1.1}""")else obj("{}"))};val scene=MapGeometry.draw(obj("""{"width":2.5,"depth":2.5}"""),inputs);assertEquals(.2,scene.spots.first().sy);assertTrue(scene.spots.all{it.box.x>=-1e-8 && it.box.y>=-1e-8 &&it.box.x+it.box.width<=2.500001&&it.box.y+it.box.depth<=2.500001})}
    @Test fun edgesAndTurns(){val x=listOf(RoomPosition(a,0,0),RoomPosition(b,0,1));assertEquals(x,HomeArrangement.moved(x,a,RoomMove.Left));val back=HomeArrangement.moved(x,b,RoomMove.Back);assertEquals(listOf(b,a),back.map{it.id});assertEquals(listOf(0,1),back.map{it.row});assertEquals(x,HomeArrangement.moved(back,b,RoomMove.Closer));assertEquals(1,HomeArrangement.moved(x,a,RoomMove.Turn).first().turn)}
    @Test fun guessedRoomAfterArrangedIndoorBeforeOutside(){val list=listOf(MapRoomSize(a,2.0,1.0,true,null),MapRoomSize(b,1.0,2.0,false,null),MapRoomSize(c,3.0,2.0,false,RoomPosition(c,108,-1,5)));val d=HomeArrangement.draw(list);assertEquals(listOf(c,b,a),d.map{it.at.id});assertEquals(2.0,d.first().box.width);assertEquals(3.0,d.first().box.depth)}
    @Test fun wallsAndFiveCentimetres(){assertEquals(.8 to 1.0,MapGeometry.shares(MapSide.Front,.2));assertEquals(.6,MapGeometry.nudged(.5,1,1.0));assertEquals(.5,MapGeometry.nudged(.5,-1,0.0))}
    @Test fun keepUnknownHomeAndLatestRoomSize(){val s=book(p(a),p(b));val f=MapForm.home(s).move(a,RoomMove.Turn);val r=row(a,"""{"width":9,"futureMap":"keep"}""");val saved=RoomMapSave.changes(s,mapOf(a to r),f,ctx).single();val m=saved.data.webField("map")!!.jsonObject;assertEquals(9,m["width"]!!.jsonPrimitive.int);assertEquals("keep",m["futureMap"]!!.jsonPrimitive.content);assertEquals(17,saved.data["future"]!!.jsonPrimitive.int);assertEquals(1,m["homeTurn"]!!.jsonPrimitive.int)}
    @Test fun noResurrectionOfMergedSpotOrOldRoom(){val s=book(p(a),p(b,parent=a));val f=MapForm.room(s,s.rooms.first()).replace(b,mapOf("x" to JsonPrimitive(.85)));val other=book(p(a));assertTrue(RoomMapSave.changes(other,mapOf(b to row(b,"{}")),f,ctx).isEmpty());assertFailsWith<RoomMapChanged>{RoomMapSave.changes(book(p(a,left=true)),emptyMap(),f,ctx)}}
    @Test fun preserveRemoteSizeWhenOnlyDepthEdited(){val s=book(p(a,"""{"width":4,"depth":3}"""));val f=MapForm.room(s,s.rooms.single()).replace(a,mapOf("depth" to JsonPrimitive(6.0)));val latest=row(a,"""{"Width":7,"depth":3,"homeTurn":2,"future":42}""");val result=RoomMapSave.changes(s,mapOf(a to latest),f,ctx).single().data.webField("map")!!.jsonObject;assertEquals(7,result.webField("width")!!.jsonPrimitive.int);assertEquals(6.0,result.webField("depth")!!.jsonPrimitive.double);assertEquals(42,result["future"]!!.jsonPrimitive.int)}
    @Test fun sameFieldAsksBeforeAnyWrite(){val s=book(p(a,"""{"width":4,"depth":3}"""));val f=MapForm.room(s,s.rooms.single()).replace(a,mapOf("width" to JsonPrimitive(7.0)));val newer=row(a,"""{"width":5,"depth":3}""");val q=assertFailsWith<MapQuestion>{RoomMapSave.changes(s,mapOf(a to newer),f,ctx)};assertEquals(a,q.id);val conflict=(q.question as EditQuestion.Newer).conflicts.single();val answer=EditAnswers().pick(conflict,EditChoice.Newer);val result=RoomMapSave.changes(s,mapOf(a to newer),f,ctx,mapOf(a to answer));assertTrue(result.isEmpty()||result.single().data.webField("map")!!.jsonObject.webField("width")!!.jsonPrimitive.double==5.0)}

    @Test fun restoredRoomDraftKeepsOldEditAndCanEditNewSpotWithoutRevivingRemoved(){
        val room=p(a,"""{"width":4,"depth":3}""");val old=p(b,parent=a)
        val initial=book(room,old)
        val edit=MapForm.room(initial,room).replace(a,mapOf("depth" to JsonPrimitive(5.0))).replace(b,mapOf("x" to JsonPrimitive(.8)))
        val restored=Json.decodeFromString<MapForm>(Json.encodeToString(edit))
        val incoming=p(c,"""{"width":0.9,"wall":"Left","y":0.3}""",parent=a)
        val pulled=book(room,incoming)
        val joined=restored.withBook(pulled)
        assertTrue(joined.missingEdited(pulled));assertEquals(edit.draft[a],joined.draft[a]);assertEquals(incoming.stored,joined.opened[c])
        val next=joined.replace(c,mapOf("y" to JsonPrimitive(.9)))
        val changed=RoomMapSave.changes(pulled,mapOf(a to row(a,room.stored.toString()),c to row(c,incoming.stored.toString()),b to row(b,"{}")),next,ctx)
        assertEquals(setOf(a,c),changed.map{it.key.id}.toSet())
        assertEquals(5.0,changed.first{it.key.id==a}.data.webField("map")!!.jsonObject["depth"]!!.jsonPrimitive.double)
        assertEquals(.9,changed.first{it.key.id==c}.data.webField("map")!!.jsonObject["y"]!!.jsonPrimitive.double)
    }
    @Test fun restoredHomeCanTurnNewRoomWhileRemovedRoomDoesNotAffectControls(){
        val initial=book(p(a),p(b))
        val old=MapForm.home(initial).move(a,RoomMove.Turn)
        val changed=book(p(a),p(c))
        val added=old.withBook(changed)
        assertEquals(old.draft[a],added.draft[a])
        val next=added.move(c,RoomMove.Turn,setOf(a,c))
        assertEquals(1,next.positions(setOf(a,c)).first{it.id==c}.turn)
        assertEquals(1,next.positions(setOf(a,c)).first{it.id==a}.turn)
        assertTrue(next.positions(setOf(a,c)).none{it.id==b})
    }
}
