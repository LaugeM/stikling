package app.stikling.core.rooms

import app.stikling.core.model.*
import app.stikling.core.pots.containerId
import app.stikling.core.sync.guid
import app.stikling.core.storage.*
import app.stikling.core.today.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class RoomMapItem(val id:String,val name:String,val at:String?,val cutting:Boolean,val shape:String,
    val botanical:String?=null,val stage:PropagationStage?=null,val seed:Boolean=false)
@Serializable
data class MapPlace(val id:String,val name:String,val outdoors:Boolean,val parent:String?,val left:Boolean,val stored:JsonObject)
@Serializable
data class MapBook(val rooms:List<MapPlace>,val spots:List<MapPlace>,val items:List<RoomMapItem>,val aliases:Map<String,String>) {
    fun canonical(id:String?)=id?.let { aliases[it]?:it }
    fun room(id:String?):MapPlace? {val key=canonical(id);return rooms.firstOrNull{it.id==key}?:spots.find{it.id==key}?.parent?.let{p->rooms.find{it.id==p}}}
    fun place(id:String)= (rooms+spots).find{it.id==id}
    fun itemsIn(id:String)=items.filter{it.at==id}
    fun scene(room:MapPlace, drafts:Map<String,JsonObject> = emptyMap())=MapGeometry.draw(drafts[room.id]?:room.stored,
        spots.filter{it.parent==room.id}.map{SpotInput(it.id,it.name,itemsIn(it.id).size,drafts[it.id]?:it.stored)})
    fun home(drafts:List<RoomPosition>?=null):List<ArrangedRoom> = HomeArrangement.draw(rooms.filter{!it.left}.map { r->
        val s=scene(r);val m=r.stored;val row=m.n("homeRow")?.toInt();val col=m.n("homeColumn")?.toInt()
        MapRoomSize(r.id,s.w,s.d,r.outdoors,if(drafts!=null)drafts.find{it.id==r.id}
            else if(row!=null && col!=null) RoomPosition(r.id,row,col,m.n("homeTurn")?.toInt()?:0) else null)
    })
}
class RoomMapReader(private val store:RecordStore,private val space:RecordSpace,private val zone:TimeZone) {
    suspend fun load(language:String):MapBook {
        val rr=RecordReader(zone)
        val raw=store.list(space,"places")
        val places=Places(raw.mapNotNull{rr.decode<Place>(it.data, keepMerges=true)})
        val source=raw.associateBy { it.key.id }
        fun info(p:Place,parent:String?)=MapPlace(p.id,p.name,places.isOutdoors(p.id),parent,p.leftOn!=null,
            (source[p.id]?.data?.webField("map") as? JsonObject)?:emptyMapObject)
        val rooms=places.rooms.map{info(it,null)}
        val spots=places.rooms.flatMap { r->places.spotsIn(r.id).map { info(it,r.id) } }
        // A container's id takes precedence over its old free-text name, even if the id
        // now points to a deleted pot. Lookup never writes to the pot or cutting.
        fun JsonObject.word(key:String)=(webField(key) as? JsonPrimitive)?.contentOrNull
        fun clean(text:String?)=text?.trim()?.split(Regex("""\s+"""))?.joinToString(" ")?.takeUnless{it.isBlank()}
        val pots=store.list(space,"pots").filter{!it.isDeleted()&&it.data.word("forPropagation")=="true"}
            .sortedWith(compareBy({app.stikling.core.sync.timestamp(it.data.word("createdAt"),zone)?.epochSeconds==0L},{it.data.word("createdAt")},{it.key.id}))
        fun container(raw:JsonObject):RawRecord? {
            val id=guid(raw.word("containerPotId"))
            if(id!=null)return pots.find{it.key.id==id}
            val name=clean(raw.word("container"))?:return null
            return pots.find{clean(it.data.word("name")).equals(name,true)}?:pots.find{it.key.id==containerId(name)}
        }
        val items=buildList {
            store.list(space,"plants").forEach{rawPlant->
                rr.decode<Plant>(rawPlant.data)?.takeIf{it.inCollection}?.let{add(RoomMapItem(it.id,it.displayName(language),places.find(it.placeId)?.id,false,"Plant",
                    botanical = if (!it.nickname.isNullOrBlank() && listOf(it.genus,it.species,it.cultivar,it.nameNote).any { word -> !word.isNullOrBlank() })
                        it.copy(nickname=null).displayName(language) else null))}
            }
            store.list(space,"propagations").forEach { rawCut->
                rr.decode<Propagation>(rawCut.data)?.takeIf{it.isActive}?.let { p->
                    val pot=container(rawCut.data)
                    val container=(pot?.data?.word("name")?:rawCut.data.word("container")).orEmpty().lowercase()
                    val dome=(rawCut.data.webField("rootingAids") as? JsonArray)?.any{(it as? JsonPrimitive)?.content in setOf("HumidityDome","4")}==true
                    val shape=Regex("""[\p{L}]+""").findAll(container).mapNotNull{m->when{
                        listOf("box","boxes","boks","kasse","dome","kuppel","tray","bakke","terrarium","greenhouse","drivhus","cloche","bag","pose","tub","bøtte","propagator").any{m.value.endsWith(it)}->"Box"
                        listOf("glass","glas","jar","jars","vase","bottle","flaske","tube","beaker").any{m.value.endsWith(it)}->"Glass"
                        else->null}}.lastOrNull()?:when{pot?.data?.word("material")?.let{it.equals("Glass",true)||it=="3"}==true->"Glass";p.medium.name=="Water"->"Glass";p.medium.name=="CormRiser"||dome->"Box";else->"Pot"}
                    add(RoomMapItem(p.id,p.displayName(language),places.find(p.placeId)?.id,true,shape,stage=p.stage,seed=p.type==PropagationType.Seed))
                }
            }
        }.sortedWith(compareBy<RoomMapItem>({it.cutting},{it.name.sortName(language)},{it.id}))
        val walked=places.rooms.flatMap{r->
            val these=items.filter{places.roomOf(it.at)?.id==r.id}
            val order=these.sortedWith(compareBy<RoomMapItem>({it.cutting},{it.at!=r.id},{places.find(it.at)?.takeIf{it.id!=r.id}?.name?.sortName(language)},{it.name.sortName(language)},{it.id}))
            if(r.roundOrder.isNullOrEmpty())order else RoundOrders.apply(order,r.roundOrder,{it.id},{it.at})
        }
        // Keep unplaced subjects: opening the home from one should explicitly say it isn't on this map.
        return MapBook(rooms,spots,walked+items.filter{places.roomOf(it.at)==null},raw.mapNotNull{r->places.find(r.key.id)?.let{r.key.id to it.id}}.toMap())
    }
}
@Serializable
data class MapForm(val roomId:String?,val opened:Map<String,JsonObject>,val drawn:Map<String,JsonObject>,val draft:Map<String,JsonObject>) {
    val dirty get()=draft!=drawn
    fun replace(id:String,fields:Map<String,JsonElement>)=copy(draft=draft+(id to JsonObject(draft.getValue(id)+fields)))
    fun positions(visible:Set<String> = draft.keys)=draft.filterKeys{it in visible}.map{(id,m)->RoomPosition(id,m.n("homeRow")!!.toInt(),m.n("homeColumn")!!.toInt(),m.n("homeTurn")!!.toInt())}
    fun move(id:String,how:RoomMove,visible:Set<String> = draft.keys)=copy(draft=draft.filterKeys{it !in visible}+HomeArrangement.moved(positions(visible),id,how).associate{it.id to pos(it)})
    private fun visible(book:MapBook):Set<String> = if(roomId==null)book.rooms.filterNot{it.left}.map{it.id}.toSet()
        else if(book.rooms.any{it.id==roomId&&!it.left})(listOf(roomId)+book.spots.filter{it.parent==roomId}.map{it.id}).toSet()
        else emptySet()
    /** A restored draft can predate a pull that added or removed places. Use the
     * new place's real baseline, retain existing unsaved values and their original
     * baselines, and never manufacture an edit of a disappeared place. */
    fun withBook(book:MapBook):MapForm {
        // A previously installed version cached the drawing's guessed enums in both copies.
        // Restore only such untouched choices; an actual typed replacement remains in the draft.
        if (roomId!=null) {
            val baseline=drawn.toMutableMap(); val pending=draft.toMutableMap()
            var repaired=false
            for ((id,raw) in opened) {
                if (id==roomId) continue
                for ((field,unknown) in listOf("kind" to MapGeometry.unknownKind(raw),"wall" to MapGeometry.unknownWall(raw))) {
                    val shown=baseline[id] ?: continue; val mine=pending[id] ?: continue
                    val original=raw.webField(field) ?: continue
                    if (!unknown || shown[field]==original) continue
                    baseline[id]=JsonObject(shown+(field to original))
                    if (mine[field]==shown[field]) pending[id]=JsonObject(mine+(field to original))
                    repaired=true
                }
            }
            if (repaired) return copy(drawn=baseline,draft=pending).withBook(book)
        }
        val fresh=if(roomId==null)home(book)else room(book,book.rooms.find{it.id==roomId&&!it.left}?:return this)
        val new=fresh.drawn.keys-drawn.keys
        if(new.isEmpty())return this
        // New home rooms go after the rows already arranged by the owner. This
        // prevents two rooms from sharing a coordinate in an older saved draft.
        var nextRow=if(roomId==null)(positions().maxOfOrNull{it.row}?:-1)+1 else 0
        val additions=new.associateWith{id->if(roomId==null)pos(RoomPosition(id,nextRow++,0,fresh.positions().first{it.id==id}.turn))else fresh.drawn.getValue(id)}
        return copy(opened=opened+fresh.opened.filterKeys{it in new},drawn=drawn+additions,draft=draft+additions)
    }
    fun missingEdited(book:MapBook):Boolean {
        val visible=visible(book)
        return draft.any{(id,value)->id !in visible && drawn[id]!=value}
    }
    companion object {
        private fun pos(at:RoomPosition)=buildJsonObject{put("homeRow",at.row);put("homeColumn",at.column);put("homeTurn",at.turn)}
        fun home(book:MapBook):MapForm {
            val drawn=book.home().associate{it.at.id to pos(it.at)}
            return MapForm(null,book.rooms.filter{it.id in drawn}.associate{it.id to it.stored},drawn,drawn)
        }
        fun room(book:MapBook,room:MapPlace):MapForm {
            val scene=book.scene(room);val drawn=buildMap {
                put(room.id,buildJsonObject{put("width",scene.w);put("depth",scene.d);put("height",scene.h)})
                for(s in scene.spots)put(s.id,buildJsonObject {
                    val sideways=s.side==MapSide.Left||s.side==MapSide.Right
                    val raw = book.place(s.id)!!.stored
                    // The scene may guess a future choice for drawing, but that is not the user choosing it.
                    put("kind",if (MapGeometry.unknownKind(raw)) raw.webField("kind")!! else JsonPrimitive(s.kind.name))
                    put("wall",if (MapGeometry.unknownWall(raw)) raw.webField("wall")!! else JsonPrimitive(s.side.name))
                    put("x",s.sx);put("y",s.sy)
                    put("width",if(sideways)s.box.depth else s.box.width);put("depth",if(sideways)s.box.width else s.box.depth)
                    put("height",if(s.kind in setOf(Furniture.Floor,Furniture.Hanging)) JsonNull else JsonPrimitive(s.h))
                    put("raised",if(s.kind in setOf(Furniture.Windowsill,Furniture.WallShelf,Furniture.Hanging)) JsonPrimitive(s.z) else JsonNull)
                    put("levels",if(s.kind==Furniture.StandingShelf) JsonPrimitive(s.levels) else JsonNull)
                })
            }
            return MapForm(room.id,drawn.keys.associateWith{book.place(it)!!.stored},drawn,drawn)
        }
    }
}
