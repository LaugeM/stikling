package app.stikling.core.maps

import app.stikling.core.rooms.*
import kotlin.math.*

enum class MapPaint { Plants, Water, Light, Pests }
data class MapPoint(val x:Float,val y:Float) {
    operator fun plus(other:MapPoint)=MapPoint(x+other.x,y+other.y)
}

enum class InkKind { Home, Spot, Subject, Count, Tag }
data class Ink(val text:String,val at:MapPoint,val width:Float,val kind:InkKind,val tile:String)
/** A non-interactive sign for the spot, independent of whether the spot has furniture or only plants. */
data class MapLamp(val spot:String,val at:MapPoint)

data class Shape(
    val id:String, val points:List<MapPoint>, val dot:Boolean=false, val group:Int=0, val level:Int=0,
    val paint:MapPaint=MapPaint.Plants, val light:Int?=null, val lampSign:MapLamp?=null,
    val target:Boolean=false, val origin:Boolean=false,
    val touch:List<MapPoint>?=null, val cords:List<MapPoint> = emptyList(), val wallFace:Boolean=false,
    val hit: MapHit = MapHit(id),
) {
    val lamp get() = lampSign != null

    fun contains(q:MapPoint):Boolean {
        val outline=touch?:points
        var inside=false;var j=outline.lastIndex
        for(i in outline.indices){val a=outline[i];val b=outline[j]
            if((a.y>q.y)!=(b.y>q.y) && q.x<(b.x-a.x)*(q.y-a.y)/(b.y-a.y)+a.x)inside=!inside
            j=i
        };return inside
    }
}
data class MapProjection(val faces:List<Shape>, val ink:List<Ink>, val density:Float=1f) {
    /** Paint these over the objects, as the web does, so a later plant cannot cover its light. */
    val lamps: List<MapLamp> get() = faces.mapNotNull { it.lampSign }

    fun hitAt(x:Float,y:Float):MapHit? {
        val p=MapPoint(x,y)
        faces.lastOrNull { it.id.isNotEmpty() && it.contains(p) }?.let { return it.hit }

        // In wall view a named spot's front is a rectangle, or just a line for a mat.
        // Like homemap.js reach/distance: allow a 44 dp finger target across its thinnest axis.
        // Real hits win; otherwise choose the nearest front, not the last padded rectangle.
        var nearest: MapHit? = null
        var best = Float.POSITIVE_INFINITY
        for (face in faces) {
            if (!face.wallFace || face.id.isEmpty()) continue
            val left = face.points.minOf { it.x }; val right = face.points.maxOf { it.x }
            val top = face.points.minOf { it.y }; val bottom = face.points.maxOf { it.y }
            val reach = ((44f * density - min(right-left,bottom-top)) / 2).coerceAtLeast(0f)
            val dx = maxOf(left-x, x-right, 0f); val dy = maxOf(top-y, y-bottom, 0f)
            val distance = dx*dx + dy*dy
            if (distance <= reach*reach && distance <= best) {
                best=distance; nearest=face.hit
            }
        }
        return nearest
    }

    /** Id-only geometry convenience; navigation and highlighting use the full hit. */
    fun pick(x:Float, y:Float):String? = hitAt(x, y)?.let { it.subject?.id ?: it.place }
}

/** extentsBySpot/drawSpotSigns: one lamp just above the left side of everything visible on this
 * spot. Keep it on one shape for the drawing, but never make the sign a touch target. */
private fun MutableList<Shape>.lampFor(tile:MapTile, first:Int, width:Float, height:Float, density:Float) {
    if (!tile.lamp || tile.paint!=MapPaint.Light || tile.floor || tile.side==null || first==size) return
    var left=Float.POSITIVE_INFINITY; var top=Float.POSITIVE_INFINITY
    for (i in first until size) for (p in this[i].touch ?: this[i].points) {
        left=min(left,p.x); top=min(top,p.y)
    }
    fun inside(value:Float, span:Float):Float {
        val margin=min(12f*density,span/2)
        return value.coerceIn(margin,span-margin)
    }
    val at=MapPoint(inside(left+6f*density,width),inside(top-4f*density,height))
    this[first]=this[first].copy(lampSign=MapLamp(tile.id,at))
}

/** Like drawHanger in homemap.js: an empty hook has a dish, not a zero-thickness piece of furniture.
 * The cords aren't a destination. The square around the dish also works when it's seen edge-on. */
private fun emptyHanger(tile: MapTile, bowl: MapPoint, hook: MapPoint, scale: Float, view: MapView): Shape {
    val wide = (scale * .13f).coerceIn(4f, 40f)
    val tall = wide * when (view) { MapView.Flat -> 1f; MapView.Angled -> .65f; MapView.Wall -> .4f }
    val dish = List(24) { i ->
        val a = 2 * PI * i / 24
        bowl + MapPoint(wide * cos(a).toFloat(), tall * sin(a).toFloat())
    }
    val touch = listOf(MapPoint(-wide,-wide), MapPoint(wide,-wide), MapPoint(wide,wide), MapPoint(-wide,wide)).map { bowl + it }
    val cords = if (view == MapView.Flat) emptyList() else
        listOf(bowl + MapPoint(-wide,0f), hook, bowl + MapPoint(wide,0f))
    return Shape(tile.id, dish, level=1, paint=tile.paint, light=tile.light,
        target=tile.target, origin=tile.origin, touch=touch, cords=cords)
}

fun projectMap(tiles:List<MapTile>,w:Double,d:Double,h:Double,view:MapView,turn:Int,width:Float,height:Float,
    floorPaint:MapPaint=MapPaint.Plants,floorLight:Int?=null,density:Float=1f):MapProjection {
    if(w<=0||d<=0||width<=0||height<=0)return MapProjection(emptyList(),emptyList(),density)
    val ink=mutableListOf<Ink>()
    val t=HomeArrangement.turn(turn)
    fun project(x:Double,y:Double,z:Double):MapPoint{
        val (u,v)=when(t){1->d-y to x;2->w-x to d-y;3->y to w-x;else->x to y}
        val (px,py)=when(view){MapView.Angled->(u-v*.62) to (v*.48+u*.12-z*.75);MapView.Flat->u to v;MapView.Wall->u to -z}
        return MapPoint(px.toFloat(),py.toFloat())
    }
    val bounds=buildList<MapPoint>{for(x in listOf(0.0,w))for(y in listOf(0.0,d))for(z in listOf(0.0,h))add(project(x,y,z))}
    val minX=bounds.minOf{it.x};val maxX=bounds.maxOf{it.x};val minY=bounds.minOf{it.y};val maxY=bounds.maxOf{it.y}
    val scale=min(width*.93f/max(.001f,maxX-minX),height*.9f/max(.001f,maxY-minY))
    fun pt(x:Double,y:Double,z:Double):MapPoint{val p=project(x,y,z);return MapPoint((width-(maxX-minX)*scale)/2+(p.x-minX)*scale,(height-(maxY-minY)*scale)/2+(p.y-minY)*scale)}
    fun face(b:FloorBox,z:Double)=listOf(pt(b.x,b.y,z),pt(b.x+b.width,b.y,z),pt(b.x+b.width,b.y+b.depth,z),pt(b.x,b.y+b.depth,z))
    val wall=listOf(MapSide.Back,MapSide.Left,MapSide.Front,MapSide.Right)[t]
    val closeup=tiles.firstOrNull { it.zoomed }?.id
    val faces=buildList<Shape>{
        if(view!=MapView.Wall)add(Shape("",face(FloorBox(0.0,0.0,w,d),0.0),level=-2,paint=floorPaint,light=floorLight))
        else add(Shape("",listOf(MapPoint(width*.03f,height*.05f),MapPoint(width*.97f,height*.05f),MapPoint(width*.97f,height*.95f),MapPoint(width*.03f,height*.95f)),level=-2))
        for(tile in tiles.sortedWith(compareBy<MapTile>({!it.floor},{project(it.box.x+it.box.width/2,it.box.y+it.box.depth/2,0.0).y}))){
            if(view==MapView.Wall&&tile.side!=null&&tile.side!=wall)continue
            val firstFace=size
            val b=tile.box;val corners=face(b,tile.top);val bottom=face(b,tile.z)
            val hanging = tile.kind == Furniture.Hanging
            // On the home map hanging spots have only their plants. A room also shows its empty dish.
            if(hanging && tile.side!=null && tile.dots.isEmpty()) {
                val x = b.x + b.width/2; val y = b.y + b.depth/2
                add(emptyHanger(tile, pt(x,y,tile.z), pt(x,y,max(h,tile.z)), scale, view))
            }
            if(!hanging && view!=MapView.Flat)for(i in 0..3) {
                val j=(i+1)%4
                // From the wall the top faces edge-on: show the spot's light on the face towards the room.
                val front=view==MapView.Wall&&i==listOf(2,1,0,3)[t]
                if(view==MapView.Wall&&!front)continue // the opposite face projects onto the same rectangle
                add(Shape(tile.id,listOf(bottom[i],bottom[j],corners[j],corners[i]),level=-1,
                    paint=if(front)tile.paint else MapPaint.Plants,light=tile.light,target=tile.target,origin=tile.origin,
                    wallFace=front && tile.side==wall && !tile.floor && !tile.zoomed))
            }
            if(!hanging && view!=MapView.Wall)add(Shape(tile.id,corners,level=if(tile.floor)0 else 1,paint=tile.paint,light=tile.light,target=tile.target,origin=tile.origin))
            if(view!=MapView.Flat&&tile.kind==Furniture.StandingShelf)
                for(i in 0 until tile.levels){val z=.08+(tile.top-.08)*i/tile.levels;add(Shape(tile.id,face(b,z),level=-1))}
            val extent=corners+bottom
            val cx=extent.map{it.x}.average().toFloat()
            val above=extent.minOf{it.y}; val below=extent.maxOf{it.y}
            tile.caption?.let { ink.add(Ink(it,MapPoint(cx,corners.map{p->p.y}.average().toFloat()),
                (corners.maxOf{p->p.x}-corners.minOf{p->p.x})*.9f,InkKind.Home,tile.id)) }
            tile.spotName?.let { ink.add(Ink(it,MapPoint(cx,if(tile.zoomed)below+15f else above-15f),width*.92f,InkKind.Spot,tile.id)) }
            val hidden=if(view==MapView.Flat&&tile.side!=null&&tile.kind==Furniture.StandingShelf)
                tile.dots.filter { it.at.level<tile.levels-1 } else emptyList()
            val badge=tile.more+hidden.size
            if(badge>0) {
                val at=MapPoint(extent.maxOf{it.x},above-5f)
                ink.add(Ink("+$badge",at,width*.6f,InkKind.Count,tile.id))
                (tile.hiddenName?:hidden.firstOrNull{it.name!=null}?.name)?.let {
                    ink.add(Ink(it,at+MapPoint(0f,-22f),width*.92f,InkKind.Subject,tile.id))
                }
            }
            val count=tile.dots.size.coerceAtLeast(1)
            val r=(scale*min(b.width,b.depth).toFloat()*.32f/sqrt(count.toFloat())).coerceIn(3f,12f)
            for(dot in tile.dots) {
                if(dot in hidden)continue
                val q=pt(dot.at.x,dot.at.y,dot.at.z+.10)
                val outline=when(dot.shape){
                    "Plant"->listOf(0f to -1.3f,.30f to -.25f,1.1f to -.63f,.69f to .28f,.42f to .61f,.26f to 1f,-.35f to 1f,-.56f to .57f,-1.05f to -.63f,-.26f to -.28f)
                    "Glass"->listOf(-.64f to -1f,.64f to -1f,.53f to 1f,-.53f to 1f)
                    "Box"->listOf(-1f to -.45f,1f to -.45f,1f to .45f,-1f to .45f)
                    else->listOf(-.86f to -.65f,.86f to -.65f,.5f to .65f,-.5f to .65f)
                }
                val poly=outline.map{(dx,dy)->MapPoint(q.x+r*dx,q.y+r*dy)}
                add(Shape(dot.id,poly,true,dot.group,paint=tile.paint,target=hanging&&tile.target,origin=hanging&&tile.origin,
                    hit=MapHit(tile.id, MapSubject(dot.id, dot.cutting))))
                dot.name?.let {ink.add(Ink(it,MapPoint(q.x,poly.minOf{p->p.y}-10f),width*.92f,InkKind.Subject,tile.id))}
                dot.tag?.let {ink.add(Ink(it,MapPoint(q.x,poly.maxOf{p->p.y}+10f),width*.7f,InkKind.Tag,tile.id))}
            }
            if(closeup==null || tile.id==closeup)lampFor(tile,firstFace,width,height,density)
        }
    }
    return MapProjection(faces,ink,density)
}
