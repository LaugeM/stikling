package app.stikling.core.rooms

import app.stikling.core.storage.webField
import kotlin.math.*
import kotlinx.serialization.json.*

enum class Furniture { Windowsill, StandingShelf, WallShelf, Hanging, Table, Floor, RaisedBed }
enum class MapSide { Back, Left, Right, Front, Middle }
enum class MapScale { Small, Medium, Large }
data class SpotMeasures(val width: Double, val depth: Double, val height: Double, val raised: Double, val levels: Int)
data class SpotInput(val id:String,val name:String,val count:Int,val map:JsonObject)
data class DrawnSpot(val id:String,val name:String,val kind:Furniture,val side:MapSide,val w:Double,val d:Double,
    val h:Double,val z:Double,val levels:Int,val sx:Double,val sy:Double,val box:FloorBox,val guessed:Boolean)
data class RoomGeometry(val w:Double,val d:Double,val h:Double,val spots:List<DrawnSpot>,val guessed:Boolean)
internal val emptyMapObject = JsonObject(emptyMap())
internal fun JsonObject.n(key:String)=(webField(key) as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
private fun <T:Enum<T>> JsonObject.e(key:String, opts:List<T>):T? {
    val p=webField(key) as? JsonPrimitive ?: return null
    return opts.firstOrNull { it.name.equals(p.content, true) } ?: p.intOrNull?.let(opts::getOrNull)
}
object MapGeometry {
    /** An opaque, non-null choice belongs to a newer reader; it is not an empty field. */
    fun unknownKind(map:JsonObject) = map.webField("kind")?.let { it!=JsonNull && map.e("kind",Furniture.entries)==null } == true
    fun unknownWall(map:JsonObject) = map.webField("wall")?.let { it!=JsonNull && map.e("wall",MapSide.entries)==null } == true
    fun size(size: MapScale) = when (size) { MapScale.Small -> 2.8 to 2.4; MapScale.Medium -> 4.2 to 3.4; MapScale.Large -> 6.0 to 4.6 }
    fun measures(k:Furniture,scale:MapScale):SpotMeasures {
        val (w,d,h,z) = when(k) {
            Furniture.Windowsill -> listOf(1.4,.28,.06,.85)
            Furniture.StandingShelf -> listOf(1.2,.4,1.75,0.0)
            Furniture.WallShelf -> listOf(1.2,.26,.05,1.35)
            Furniture.Hanging -> listOf(.9,.4,0.0,1.5)
            Furniture.Floor -> listOf(1.2,.8,0.0,0.0)
            Furniture.RaisedBed -> listOf(1.8,.8,.35,0.0)
            Furniture.Table -> listOf(1.3,.75,.73,0.0)
        }
        val s= when(scale){MapScale.Small -> if(k==Furniture.Hanging) .45 else .65;MapScale.Large->1.5;else->1.0}
        return SpotMeasures(round(w*s*100)/100,d,h,z,if(k==Furniture.StandingShelf) 3+scale.ordinal else 1)
    }
    fun along(s:DrawnSpot)=when(s.side){MapSide.Left->1-s.sy; MapSide.Right->s.sy; MapSide.Front->1-s.sx; else->s.sx}
    fun shares(side:MapSide, along:Double):Pair<Double,Double>{
        val a=along.coerceIn(0.0,1.0)
        return when(side){MapSide.Left->0.0 to 1-a; MapSide.Right->1.0 to a; MapSide.Front->1-a to 1.0; MapSide.Back->a to 0.0; MapSide.Middle->a to .5}
    }
    fun nudged(at:Double,dir:Int,free:Double)=if(free<=.01) at else (at+dir*.1/free).coerceIn(0.0,1.0)
    private fun wallFrom(x:Double?,y:Double?):MapSide? = when {
        x==null && y==null->null; y==null || y<=0 ->MapSide.Back; x==null || x<=0->MapSide.Left
        x>=1->MapSide.Right; y>=1->MapSide.Front; else->MapSide.Middle
    }
    fun draw(map:JsonObject, inputs:List<SpotInput>):RoomGeometry {
        val default=size(if(inputs.size>8) MapScale.Large else MapScale.Medium)
        val w=map.n("width")?.coerceIn(1.0,20.0)?:default.first
        val d=map.n("depth")?.coerceIn(1.0,20.0)?:default.second
        val h=map.n("height")?.coerceIn(1.8,6.0)?:2.4
        val seeds=inputs.map { i->
            val m=i.map; val named=m.e("kind",Furniture.entries);val kind=named?:MapNames.guess(i.name)?:Furniture.Table
            val preset=measures(kind,when(i.count){in 0..3->MapScale.Small;in 4..8->MapScale.Medium;else->MapScale.Large})
            val x=m.n("x")?.coerceIn(0.0,1.0);val y=m.n("y")?.coerceIn(0.0,1.0)
            val chosen=m.e("wall",MapSide.entries);val side=chosen?:wallFrom(x,y)
            val guessed=named==null&&chosen==null&&listOf("x","y","width","depth","height","levels","raised").none{ m.n(it)!=null }
            SpotSeed(i,kind,side,x,y,m.n("width")?.coerceIn(.15,20.0)?:preset.width,m.n("depth")?.coerceIn(.15,20.0)?:preset.depth,
                m.n("height")?.coerceIn(0.0,6.0)?:preset.height,m.n("raised")?.coerceIn(0.0,6.0)?:preset.raised,
                m.n("levels")?.toInt()?.coerceIn(1,8)?:preset.levels,guessed)
        }
        arrangeSeeds(seeds,w,d)
        val spots=seeds.map { s ->
            val kind=s.kind;val side=s.side?:MapSide.Middle
            val height=when(kind){Furniture.Floor,Furniture.Hanging->0.0;Furniture.Windowsill,Furniture.WallShelf->s.height.coerceIn(.02,h-.2);Furniture.StandingShelf->s.height.coerceIn(.3,h);else->s.height.coerceIn(.1,h)}
            val z=when(kind){Furniture.Windowsill,Furniture.WallShelf,Furniture.Hanging->s.raised.coerceIn(0.0,h-.2-height);else->0.0}
            DrawnSpot(s.i.id,s.i.name,kind,side,s.width,s.depth,height,z,s.levels,s.x?:.5,s.y?:.5,s.box(w,d),s.guessed)
        }
        return RoomGeometry(w,d,h,spots,map.n("width")==null&&map.n("depth")==null&&spots.all{it.guessed})
    }
}
internal data class SpotSeed(val i:SpotInput,val kind:Furniture,var side:MapSide?,var x:Double?,var y:Double?,
    var width:Double,var depth:Double,val height:Double,val raised:Double,val levels:Int,val guessed:Boolean){
    fun box(w:Double,d:Double):FloorBox {
        val across=side!=MapSide.Left && side!=MapSide.Right
        val bw=min(if(across)width else depth,w); val bd=min(if(across)depth else width,d)
        val sx=when(side){MapSide.Left->0.0;MapSide.Right->1.0;else->x?:.5}
        val sy=when(side){MapSide.Back->0.0;MapSide.Front->1.0;else->y?:.5}
        return FloorBox(sx*(w-bw),sy*(d-bd),bw,bd)
    }
}
