package app.stikling.core.maps

import app.stikling.core.rooms.*

data class MapDot(val id: String, val shape: String, val group: Int, val at: Stand,
    val name: String? = null, val tag: String? = null, val cutting: Boolean = false)

/** Coordinates stay in metres until projection. A close-up moves the furniture and its occupants together. */
data class MapTile(
    val id:String, val box:FloorBox, val z:Double=0.0, val top:Double=.05,
    val dots:List<MapDot> = emptyList(), val floor:Boolean=false, val side:MapSide?=null,
    val kind:Furniture?=null, val levels:Int=1, val paint:MapPaint=MapPaint.Plants,
    val light:Int?=null, val lamp:Boolean=false, val caption:String?=null, val spotName:String?=null,
    val zoomed:Boolean=false, val hiddenName:String?=null, val more:Int=0, val target:Boolean=false, val origin:Boolean=false,
) {
    fun shifted(dx:Double,dy:Double)=copy(box=box.copy(x=box.x+dx,y=box.y+dy),
        dots=dots.map { it.copy(at=it.at.copy(x=it.at.x+dx,y=it.at.y+dy)) })
}

fun roomTiles(scene:RoomGeometry,room:String,items:List<RoomMapItem>,floorName:String,
    focus:MapFocus,paint:MapPaint,overlay:MapColourBook?,lightTags:Map<String,String>,waterTags:Map<String,String>):List<MapTile> {
    val byPlace=items.groupBy { it.at }
    val selectedItem = focus.selectedItem(items)
    val from = selectedItem?.takeIf { it.id == focus.moving }?.at
    fun occupied(tile:MapTile,name:String,here:List<RoomMapItem>,stands:List<Stand>):MapTile {
        val dots=stands.mapIndexed { i,at ->
            val item=here[i]
            val group=when(paint) {
                MapPaint.Plants -> if(item.cutting)1 else 0
                MapPaint.Water -> overlay?.water?.get(item.id)?.group?.ordinal?:MapWater.NotLogged.ordinal
                MapPaint.Light -> if(item.cutting)1 else 0
                MapPaint.Pests -> overlay?.pests?.get(item.id)?.mark?.ordinal?:MapPest.None.ordinal
            }
            MapDot(item.id,item.shape,group,at,item.name.takeIf{focus.zoomed&&selectedItem==item},
                waterTags[item.id].takeIf{focus.zoomed&&focus.spot==tile.id}, item.cutting)
        }
        val title=name.takeIf { focus.spot==tile.id }?.let {
            lightTags[tile.id]?.let { lux -> "$it · $lux" }?:it
        }
        return tile.copy(dots=dots,paint=paint,light=overlay?.light?.get(tile.id)?.level,
            lamp=paint==MapPaint.Light&&overlay?.light?.get(tile.id)?.lamps?.isNotEmpty()==true,
            spotName=title,zoomed=focus.zoomed&&focus.spot==tile.id,hiddenName=here.drop(stands.size).firstOrNull{focus.zoomed&&it==selectedItem}?.name,
            more=here.size-stands.size,target=from!=null&&tile.id!=from&&tile.id!=room,origin=tile.id==from)
    }
    return buildList {
        for(s in scene.spots) {
            val here=byPlace[s.id].orEmpty()
            add(occupied(MapTile(s.id,s.box,s.z,s.z+s.h,side=s.side,kind=s.kind,levels=s.levels),s.name,here,s.stands(here.size)))
        }
        val loose=byPlace[room].orEmpty()
        scene.floorStand(loose.size)?.let { f ->
            add(occupied(MapTile(room,f.box,0.0,0.0,floor=true,side=MapSide.Middle),floorName,loose,f.points))
        }
    }
}

/** HomeMapView.DrawingOf. The home keeps room names over floors; it doesn't label each spot or plant. */
fun homeTiles(book:MapBook,arr:List<ArrangedRoom>,wanted:String?=null, wantedCutting:Boolean?=null):List<MapTile> = buildList {
    for(r in arr){
        val room=book.place(r.at.id)?:continue;val scene=book.scene(room);val base=r.box
        add(MapTile(room.id,base,top=.035,floor=true,caption=room.name))
        fun onHome(b:FloorBox):FloorBox {
            val local=when(r.at.turn){
                1->FloorBox(scene.d-b.y-b.depth,b.x,b.depth,b.width)
                2->FloorBox(scene.w-b.x-b.width,scene.d-b.y-b.depth,b.width,b.depth)
                3->FloorBox(b.y,scene.w-b.x-b.width,b.depth,b.width)
                else->b
            }
            return local.copy(x=base.x+local.x,y=base.y+local.y)
        }
        fun include(b:FloorBox,z:Double,top:Double,here:List<RoomMapItem>,stands:List<Stand>,kind:Furniture?,levels:Int) {
            val selected=homePicks(stands.size,here.indexOfFirst { it.id==wanted && (wantedCutting==null || it.cutting==wantedCutting) })
            val dots=selected.map { i ->
                val item=here[i];val at=stands[i];val p=onHome(FloorBox(at.x,at.y,0.0,0.0))
                MapDot(item.id,item.shape,if(item.cutting)1 else 0,Stand(p.x,p.y,.035+at.z*.35), cutting=item.cutting)
            }
            add(MapTile(room.id,onHome(b),.035+z*.35,.035+top*.35,dots,kind=kind,levels=levels,more=here.size-dots.size))
        }
        for(spot in scene.spots) {
            val here=book.itemsIn(spot.id)
            include(spot.box,spot.z,spot.z+spot.h,here,spot.stands(here.size),spot.kind,spot.levels)
        }
        val loose=book.itemsIn(room.id)
        scene.floorStand(loose.size)?.let { include(it.box,0.0,0.0,loose,it.points,null,1) }
    }
}
