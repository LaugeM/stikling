package app.stikling.core.maps

import app.stikling.core.rooms.*
import kotlin.math.*
import kotlinx.serialization.Serializable

enum class MapView { Angled, Flat, Wall }

/** One saveable selection drives the drawing, its card, the list and the move panel. */
@Serializable
data class MapFocus(
    val spot:String?=null, val subject:String?=null, val zoomed:Boolean=false,
    val moving:String?=null, val view:MapView=MapView.Angled, val turn:Int=0,
    val subjectIsCutting:Boolean?=null,
) {
    /** An old saved view may have only an id. Do not guess if two records match. */
    fun selectedItem(items: List<RoomMapItem>): RoomMapItem? = if (subject == null) null else
        items.singleOrNull { it.at == spot && it.id == subject && (subjectIsCutting == null || it.cutting == subjectIsCutting) }

    fun pick(place:String, item:String?, side:MapSide?, cutting:Boolean?=null):MapFocus {
        val camera=if(view==MapView.Wall&&side==MapSide.Middle)MapView.Angled else view
        return copy(spot=place,subject=item,subjectIsCutting=cutting,zoomed=true,view=camera,
            turn=if(camera==MapView.Wall)wallTurn(side)?:turn else turn)
    }

    fun startMove()=copy(moving=subject,zoomed=false)
    fun whole()=if(moving!=null)copy(zoomed=false) else copy(spot=null,subject=null,subjectIsCutting=null,zoomed=false)
    fun follow(place:String?, item:String, side:MapSide?, cutting:Boolean?=null):MapFocus {
        val done=copy(moving=null)
        return if(place==null)done.whole() else done.pick(place,item,side,cutting)
    }

    fun look(chosen:MapView, side:MapSide?)=copy(view=chosen,zoomed=false,
        turn=if(chosen==MapView.Wall)wallTurn(side)?:turn else turn)
    fun rotate()=copy(turn=(turn+1)%4,zoomed=false)

    companion object {
        fun wallTurn(side:MapSide?):Int?=when(side) {
            MapSide.Back->0; MapSide.Left->1; MapSide.Front->2; MapSide.Right->3; else->null
        }
    }
}

data class Stand(val x:Double,val y:Double,val z:Double,val level:Int=0)
data class FloorStand(val box:FloorBox,val points:List<Stand>)

private const val mostShown=12

/** RoomMap.Plants.Stand: walk the upper boards first, left to right when facing the wall from inside the room. */
fun DrawnSpot.stands(count:Int):List<Stand> {
    val size=count.coerceIn(0,mostShown)
    val boards=if(kind==Furniture.StandingShelf) levels else 1
    val sideways=side==MapSide.Left||side==MapSide.Right
    val along=if(sideways)box.depth else box.width
    val out=if(sideways)box.width else box.depth
    return buildList {
        for(i in 0 until boards) {
            val n=size/boards+if(i<size%boards)1 else 0
            if(n==0)continue
            val level=boards-i-1
            val high=if(kind==Furniture.StandingShelf) round((.08+(h-.08)*level/boards)*1000)/1000 else z+h
            var rows=1
            fun apart(rows:Int)=min(along/ceil(n.toDouble()/rows),out/rows)
            if(kind!=Furniture.Hanging)for(more in 2..n)if(apart(more)>apart(rows)+1e-6)rows=more
            for(row in 0 until rows) {
                val across=n/rows+if(row<n%rows)1 else 0
                for(column in 0 until across) {
                    val u=along*(column+.5)/across;val v=out*(row+.5)/rows
                    val (x,y)=when(side) {
                        MapSide.Left -> box.x+v to box.y+box.depth-u
                        MapSide.Right -> box.x+box.width-v to box.y+u
                        MapSide.Front -> box.x+box.width-u to box.y+box.depth-v
                        else -> box.x+u to box.y+v
                    }
                    add(Stand(x,y,high,level))
                }
            }
        }
    }
}

/** RoomMap.Plants.ElsewhereIn: use the nearest free points, try a tighter grid, and only then allow furniture. */
fun RoomGeometry.floorStand(count:Int):FloorStand? {
    if(count<=0)return null
    val needed=min(count,mostShown)
    val furniture=spots.filter { it.kind in setOf(Furniture.StandingShelf,Furniture.Table,Furniture.Floor,Furniture.RaisedBed) }.map { it.box }
    fun free(p:Stand)=furniture.none { b ->
        p.x<b.x+b.width+.1-1e-6 && b.x<p.x+.1-1e-6 &&
            p.y<b.y+b.depth+.1-1e-6 && b.y<p.y+.1-1e-6
    }
    var points=emptyList<Stand>()
    for((step,anywhere) in listOf(.5 to false,.25 to false,.125 to false,.25 to true,.125 to true)) {
        val margin=min(.25,step)
        val across=((w/2-margin)/step+1e-6).toInt()
        val down=((d/2-margin)/step+1e-6).toInt()
        // Only keep the nearest twelve; a large room doesn't need a full grid sorted or retained.
        val nearest=mutableListOf<Pair<Int,Stand>>()
        for(j in -down..down)for(i in -across..across) {
            val distance=i*i+j*j
            if(nearest.size==needed&&distance>=nearest.last().first)continue
            val p=Stand(w/2+i*step,d/2+j*step,0.0)
            if(!anywhere&&!free(p))continue
            val at=nearest.indexOfFirst { it.first>distance }.let { if(it<0)nearest.size else it }
            nearest.add(at,distance to p)
            if(nearest.size>needed)nearest.removeAt(needed)
        }
        points=nearest.map { it.second }
        if(points.size==needed)break
    }
    val x=max(0.0,points.minOf { it.x }-.15);val y=max(0.0,points.minOf { it.y }-.15)
    return FloorStand(FloorBox(x,y,min(w,points.maxOf { it.x }+.15)-x,min(d,points.maxOf { it.y }+.15)-y),points)
}

/** The home draws five spread samples of what its room can draw, preferring the requested subject. */
fun homePicks(count:Int,wanted:Int?):List<Int> {
    val n=count.coerceIn(0,mostShown)
    if(n<=5)return (0 until n).toList()
    val picks=MutableList(5){i->round(i*(n-1)/4.0).toInt()}
    if(wanted!=null&&wanted in 0 until n&&wanted !in picks) {
        val nearest=picks.indices.minBy { abs(picks[it]-wanted) }
        picks[nearest]=wanted;picks.sort()
    }
    return picks
}
