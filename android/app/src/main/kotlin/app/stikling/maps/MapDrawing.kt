package app.stikling.maps

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.core.rooms.*
import kotlin.math.*

internal enum class MapPaint { Plants, Water, Light, Pests }
internal enum class DrawingView { Angled, Flat, Wall }
internal data class MapTile(val id:String,val box:FloorBox,val z:Double=0.0,val top:Double=.05,
    val dots:List<Pair<String,Int>> = emptyList(),val floor:Boolean=false,val side:MapSide?=null,val kind:Furniture?=null,val levels:Int=1,val symbols:Map<String,String> = emptyMap(),val paint:MapPaint=MapPaint.Plants,val light:Int?=null,val lamp:Boolean=false,val caption:String?=null)
private data class Shape(val id:String,val points:List<Offset>,val dot:Boolean=false,val group:Int=0,val level:Int=0,val paint:MapPaint=MapPaint.Plants,val light:Int?=null,val lamp:Boolean=false,val caption:String?=null){
    fun contains(q:Offset):Boolean {
        var inside=false;var j=points.lastIndex
        for(i in points.indices){val a=points[i];val b=points[j]
            if((a.y>q.y)!=(b.y>q.y) && q.x<(b.x-a.x)*(q.y-a.y)/(b.y-a.y)+a.x)inside=!inside
            j=i
        };return inside
    }
}
private fun shapes(tiles:List<MapTile>,w:Double,d:Double,h:Double,view:DrawingView,turn:Int,width:Float,height:Float):List<Shape>{
    if(w<=0||d<=0)return emptyList()
    val t=HomeArrangement.turn(turn)
    fun project(x:Double,y:Double,z:Double):Offset{
        val (u,v)=when(t){1->d-y to x;2->w-x to d-y;3->y to w-x;else->x to y}
        val (px,py)=when(view){DrawingView.Angled->(u-v*.62) to (v*.48+u*.12-z*.75);DrawingView.Flat->u to v;DrawingView.Wall->u to -z}
        return Offset(px.toFloat(),py.toFloat())
    }
    val bounds=buildList<Offset>{for(x in listOf(0.0,w))for(y in listOf(0.0,d))for(z in listOf(0.0,h))add(project(x,y,z))}
    val minX=bounds.minOf{it.x};val maxX=bounds.maxOf{it.x};val minY=bounds.minOf{it.y};val maxY=bounds.maxOf{it.y}
    val scale=min(width*.93f/max(.001f,maxX-minX),height*.9f/max(.001f,maxY-minY))
    fun pt(x:Double,y:Double,z:Double):Offset{val p=project(x,y,z);return Offset((width-(maxX-minX)*scale)/2+(p.x-minX)*scale,(height-(maxY-minY)*scale)/2+(p.y-minY)*scale)}
    fun face(b:FloorBox,z:Double)=listOf(pt(b.x,b.y,z),pt(b.x+b.width,b.y,z),pt(b.x+b.width,b.y+b.depth,z),pt(b.x,b.y+b.depth,z))
    val wall=listOf(MapSide.Back,MapSide.Left,MapSide.Front,MapSide.Right)[t]
    return buildList{
        if(view!=DrawingView.Wall)add(Shape("",face(FloorBox(0.0,0.0,w,d),0.0),level=-2))
        else add(Shape("",listOf(Offset(width*.03f,height*.05f),Offset(width*.97f,height*.05f),Offset(width*.97f,height*.95f),Offset(width*.03f,height*.95f)),level=-2))
        for(tile in tiles.sortedWith(compareBy<MapTile>({!it.floor},{project(it.box.x+it.box.width/2,it.box.y+it.box.depth/2,0.0).y}))){
            if(view==DrawingView.Wall&&tile.side!=null&&tile.side!=wall)continue
            val b=tile.box;val corners=face(b,tile.top);val bottom=face(b,tile.z)
            if(view!=DrawingView.Flat)for(i in 0..3){val j=(i+1)%4;add(Shape(tile.id,listOf(bottom[i],bottom[j],corners[j],corners[i]),level=-1))}
            if(view!=DrawingView.Wall)add(Shape(tile.id,corners,level=if(tile.floor)0 else 1,paint=tile.paint,light=tile.light,lamp=tile.lamp,caption=tile.caption))
            if(view!=DrawingView.Flat&&tile.kind==Furniture.StandingShelf)
                for(i in 0 until tile.levels){val z=.08+(tile.top-.08)*i/tile.levels;add(Shape(tile.id,face(b,z),level=-1))}
            val dotList=tile.dots.take(12);val n=ceil(sqrt(dotList.size.toDouble())).toInt().coerceAtLeast(1)
            dotList.forEachIndexed{i,dot->
                val rows=ceil(dotList.size.toDouble()/n).toInt().coerceAtLeast(1);val x=b.x+(i%n+.5)*b.width/n;val y=b.y+(i/n+.5)*b.depth/rows
                val level=if(tile.kind==Furniture.StandingShelf) (tile.levels-1-i*tile.levels/dotList.size).coerceAtLeast(0) else 0
                val z=if(tile.kind==Furniture.StandingShelf) .08+(tile.top-.08)*level/tile.levels else tile.top
                val q=pt(x,y,z+.10); val r=(scale*min(b.width/n,b.depth/rows).toFloat()*.18f).coerceIn(3f,12f)
                val outline=when(tile.symbols[dot.first]){
                    "Plant"->listOf(0f to -1.3f,.30f to -.25f,1.1f to -.63f,.69f to .28f,.42f to .61f,.26f to 1f,-.35f to 1f,-.56f to .57f,-1.05f to -.63f,-.26f to -.28f)
                    "Glass"->listOf(-.64f to -1f,.64f to -1f,.53f to 1f,-.53f to 1f)
                    "Box"->listOf(-1f to -.45f,1f to -.45f,1f to .45f,-1f to .45f)
                    else->listOf(-.86f to -.65f,.86f to -.65f,.5f to .65f,-.5f to .65f)
                }
                val poly=outline.map{(dx,dy)->Offset(q.x+r*dx,q.y+r*dy)}
                add(Shape(dot.first,poly,true,dot.second,paint=tile.paint))
            }
        }
    }
}
/** The drawing can be tapped, but every room, spot and individual plant also has a separately focusable control below. */
@Composable
internal fun MapDrawing(w:Double,d:Double,h:Double,tiles:List<MapTile>,view:DrawingView,turn:Int,selected:String?,label:String,onPick:(String)->Unit){
    val palette=MaterialTheme.colorScheme;val onPickNow by rememberUpdatedState(onPick)
    Canvas(Modifier.fillMaxWidth().height(238.dp).semantics{contentDescription=label}
        .pointerInput(w,d,h,tiles,view,turn){detectTapGestures{q->shapes(tiles,w,d,h,view,turn,size.width.toFloat(),size.height.toFloat())
            .lastOrNull{it.id.isNotEmpty()&&it.contains(q)}?.let{onPickNow(it.id)}}}){
        val dark=palette.surface.luminance()<.5f
        val water=if(dark)listOf(Color(0xff8cc8f5),Color(0xff4f8fc0),Color(0xff38678a))else listOf(Color(0xff1f5f94),Color(0xff5b96c4),Color(0xffa7c8e4))
        val light=if(dark)listOf(Color(0xff414c45),Color(0xff6c7258),Color(0xffb8a64f),Color(0xfff2d659))else listOf(Color(0xff7d8a80),Color(0xffa9b08f),Color(0xffdccb7a),Color(0xfff6dd6a))
        val colors=listOf(palette.primary,palette.tertiary,palette.secondary,palette.error,palette.outline)
        val faces=shapes(tiles,w,d,h,view,turn,size.width,size.height)
        for(s in faces){
            val path=Path().apply {moveTo(s.points[0].x,s.points[0].y);s.points.drop(1).forEach{lineTo(it.x,it.y)};close()}
            val fill=when {
                s.dot&&s.paint==MapPaint.Water->water.getOrNull(s.group)?:Color.Transparent
                s.dot&&s.paint==MapPaint.Pests->if(s.group==MapPest.Seen.ordinal)palette.error else palette.outline
                s.dot->colors[if(s.paint==MapPaint.Light)0 else s.group.mod(colors.size)]
                s.paint==MapPaint.Light&&s.light!=null->light[s.light]
                s.id==selected->palette.primaryContainer
                s.level< -1->palette.surfaceVariant
                s.level<0->palette.secondaryContainer
                else->palette.surface
            }
            drawPath(path,fill)
            val outlined=s.paint==MapPaint.Light&&s.light==null&&!s.dot
            val dash=if(outlined)PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(),3.dp.toPx())) else null
            drawPath(path,if(s.id==selected)palette.primary else palette.outline,style=Stroke(if(s.id==selected)3.dp.toPx() else 1.dp.toPx(),pathEffect=dash))
            val center=Offset(s.points.map{it.x}.average().toFloat(),s.points.map{it.y}.average().toFloat())
            if(s.lamp){val peak=Offset(center.x,center.y-5.dp.toPx());drawLine(palette.onSurface,peak,Offset(center.x-4.dp.toPx(),center.y),2.dp.toPx());drawLine(palette.onSurface,peak,Offset(center.x+4.dp.toPx(),center.y),2.dp.toPx());drawLine(palette.onSurface,Offset(center.x-4.dp.toPx(),center.y),Offset(center.x+4.dp.toPx(),center.y),1.dp.toPx())}
            if(s.dot&&s.paint==MapPaint.Pests&&s.group!=0){
                val ring=if(s.group==MapPest.Checked.ordinal)palette.outline else palette.error
                val dashed=if(s.group==MapPest.InCase.ordinal)PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(),2.dp.toPx()))else null
                val radius=(s.points.maxOf{it.x}-s.points.minOf{it.x})*.8f+2.dp.toPx()
                drawCircle(ring,radius,center,style=Stroke(1.5.dp.toPx(),pathEffect=dashed))
                if(s.group==MapPest.Checked.ordinal){
                    drawLine(ring,center+Offset(-4f,0f),center+Offset(-1f,3f),2f)
                    drawLine(ring,center+Offset(-1f,3f),center+Offset(5f,-4f),2f)
                }
            }
        }
        // Paint labels last: a high shelf must not hide a room's name. Every full
        // unabridged name, including overflow items, is available in the list too.
        val stroke=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply{
            textSize=13.sp.toPx();textAlign=android.graphics.Paint.Align.CENTER
        }
        for(face in faces){val caption=face.caption?:continue
            val x=face.points.map{it.x}.average().toFloat();val y=face.points.map{it.y}.average().toFloat()
            val available=(face.points.maxOf{it.x}-face.points.minOf{it.x})*.9f
            val cut=stroke.breakText(caption,true,available,null)
            val label=if(cut>=caption.length)caption else if(cut>2)caption.take(cut-2)+"..." else continue
            stroke.color=palette.surface.toArgb();stroke.style=android.graphics.Paint.Style.STROKE;stroke.strokeWidth=3.dp.toPx()
            drawContext.canvas.nativeCanvas.drawText(label,x,y,stroke)
            stroke.color=palette.onSurface.toArgb();stroke.style=android.graphics.Paint.Style.FILL
            drawContext.canvas.nativeCanvas.drawText(label,x,y,stroke)
        }
    }
}
internal fun homeTiles(book:MapBook,arr:List<ArrangedRoom>):List<MapTile> = buildList {
    for(r in arr){
        val room=book.place(r.at.id)?:continue;val scene=book.scene(room);val base=r.box
        add(MapTile(room.id,base,top=.035,floor=true,caption=room.name))
        fun onHome(b:FloorBox):FloorBox{
            val (x,y,w,d)=when(r.at.turn){
                1->listOf(scene.d-b.y-b.depth,b.x,b.depth,b.width)
                2->listOf(scene.w-b.x-b.width,scene.d-b.y-b.depth,b.width,b.depth)
                3->listOf(b.y,scene.w-b.x-b.width,b.depth,b.width)
                else->listOf(b.x,b.y,b.width,b.depth)
            }
            return FloorBox(base.x+x,base.y+y,w,d)
        }
        for(spot in scene.spots){
            val on=book.itemsIn(spot.id)
            // Picking anything here opens its room; the room screen has the individual items.
            add(MapTile(room.id,onHome(spot.box),.035+spot.z*.35,.035+(spot.z+spot.h)*.35,
                on.take(5).map{it.id to if(it.cutting)1 else 0},kind=spot.kind,levels=spot.levels,symbols=on.associate{it.id to it.shape},caption=(on.size-5).takeIf{it>0}?.let{"+"+it}))
        }
        val loose=book.itemsIn(room.id)
        if(loose.isNotEmpty())add(MapTile(room.id,onHome(FloorBox(scene.w*.4,scene.d*.4,scene.w*.2,scene.d*.2)),top=.04,
            dots=loose.take(5).map{it.id to if(it.cutting)1 else 0},symbols=loose.associate{it.id to it.shape},caption=(loose.size-5).takeIf{it>0}?.let{"+"+it}))
    }
}
