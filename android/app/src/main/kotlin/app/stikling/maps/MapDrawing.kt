package app.stikling.maps

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.core.maps.*
import app.stikling.core.rooms.MapPest
import kotlin.math.*

internal typealias DrawingView = app.stikling.core.maps.MapView

internal val MapDrawingHeight = 238.dp
/** The drawing can be tapped, but every room, spot and individual plant also has a separately focusable control below. */
@Composable
internal fun MapDrawing(w:Double,d:Double,h:Double,tiles:List<MapTile>,view:DrawingView,turn:Int,selected:MapHit?,label:String,floorPaint:MapPaint=MapPaint.Plants,floorLight:Int?=null,onPick:(MapHit)->Unit){
    val palette=MaterialTheme.colorScheme;val onPickNow by rememberUpdatedState(onPick)
    val pixelsPerDp=LocalDensity.current.density
    Canvas(Modifier.fillMaxWidth().height(MapDrawingHeight).semantics{contentDescription=label}
        .pointerInput(w,d,h,tiles,view,turn,pixelsPerDp){detectTapGestures{q->
            projectMap(tiles,w,d,h,view,turn,size.width.toFloat(),size.height.toFloat(),density=pixelsPerDp).hitAt(q.x,q.y)?.let(onPickNow)
        }}){
        val dark=palette.surface.luminance()<.5f
        val colors=listOf(palette.primary,palette.tertiary,palette.secondary,palette.error,palette.outline)
        val drawing=projectMap(tiles,w,d,h,view,turn,size.width,size.height,floorPaint,floorLight,pixelsPerDp)
        val (faces,ink)=drawing
        for(s in faces){
            val path=Path().apply {moveTo(s.points[0].x,s.points[0].y);s.points.drop(1).forEach{lineTo(it.x,it.y)};close()}
            val fill=when {
                s.dot&&s.paint==MapPaint.Water->waterColour(dark,s.group)
                s.dot&&s.paint==MapPaint.Pests->if(s.group==MapPest.Seen.ordinal)palette.error else palette.outline
                s.dot->colors[s.group.mod(colors.size)]
                s.paint==MapPaint.Light&&s.light!=null->lightColour(dark,s.light)
                s.hit==selected->palette.primaryContainer
                s.level< -1->palette.surfaceVariant
                s.level<0->palette.secondaryContainer
                else->palette.surface
            }
            if(s.cords.isNotEmpty()){
                val cord=Path().apply { moveTo(s.cords.first().x,s.cords.first().y); s.cords.drop(1).forEach { lineTo(it.x,it.y) } }
                drawPath(cord,palette.outline,style=Stroke(1.dp.toPx()))
            }
            drawPath(path,fill)
            val outlined=s.paint==MapPaint.Light&&s.light==null&&!s.dot
            val dash=if(outlined||s.origin)PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(),3.dp.toPx())) else null
            val strong=s.hit==selected||s.target||s.origin
            val edge=if(strong)palette.primary else palette.outline
            val stroke=if(strong)3.dp.toPx() else 1.dp.toPx()
            if(s.wallFace && s.points.all { it.y == s.points.first().y }){
                // A named level floor mark is drawn edge-on in this view, not as a filled polygon.
                val y=s.points.first().y
                drawLine(edge,Offset(s.points.minOf{it.x},y),Offset(s.points.maxOf{it.x},y),strokeWidth=stroke,pathEffect=dash)
            } else drawPath(path,edge,style=Stroke(stroke,pathEffect=dash))
            if(s.dot&&s.paint==MapPaint.Pests&&s.group!=0){
                val center=Offset(s.points.map{it.x}.average().toFloat(),s.points.map{it.y}.average().toFloat())
                val mark=MapPest.entries[s.group]
                val radius=(s.points.maxOf{it.x}-s.points.minOf{it.x})*.8f+2.dp.toPx()
                pestSign(mark,center,radius,if(mark==MapPest.Checked)palette.outline else palette.error,palette.errorContainer)
            }
        }
        for(lamp in drawing.lamps)growLight(lamp.at,palette.onSurface,palette.surface)
        // Paint labels last: a high shelf must not hide a room's name. Every full
        // unabridged name, including overflow items, is available in the list too.
        val pen=android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize=13.sp.toPx();textAlign=android.graphics.Paint.Align.CENTER
        }
        data class Label(val ink:Ink,val text:String,val rect:android.graphics.RectF,val baseline:Float)
        val labels=ink.mapNotNull { mark->
            val word=android.text.TextUtils.ellipsize(mark.text,pen,mark.width.coerceAtLeast(1f),android.text.TextUtils.TruncateAt.END).toString()
            if(word.isEmpty())return@mapNotNull null
            val half=pen.measureText(word)/2
            val cx=mark.at.x.coerceIn(half.coerceAtMost(size.width/2),(size.width-half).coerceAtLeast(size.width/2))
            val height=pen.descent()-pen.ascent()
            val top=(mark.at.y-height/2).coerceIn(0f,(size.height-height).coerceAtLeast(0f))
            Label(mark,word,android.graphics.RectF(cx-half,top,cx+half,top+height),top-pen.ascent())
        }
        for(mark in labels) {
            // A picked subject's name takes precedence over its spot label when they meet.
            if(mark.ink.kind==InkKind.Spot&&labels.any { it.ink.kind==InkKind.Subject&&it.ink.tile==mark.ink.tile&&
                    android.graphics.RectF.intersects(it.rect,mark.rect) })continue
            val x=mark.rect.centerX()
            pen.color=palette.surface.toArgb();pen.style=android.graphics.Paint.Style.STROKE;pen.strokeWidth=3.dp.toPx()
            drawContext.canvas.nativeCanvas.drawText(mark.text,x,mark.baseline,pen)
            pen.color=palette.onSurface.toArgb();pen.style=android.graphics.Paint.Style.FILL
            drawContext.canvas.nativeCanvas.drawText(mark.text,x,mark.baseline,pen)
        }
    }
}

/** Spot signs are painted over the room, not individually on the plants under the same light. */
private fun DrawScope.growLight(point: MapPoint, ink: Color, background: Color) {
    val cx=point.x; val cy=point.y
    fun pos(x:Float,y:Float)=Offset(cx+x*density,cy+y*density)
    val shade=Path().apply {
        moveTo(cx-5.5f*density,cy+1.5f*density); lineTo(cx+5.5f*density,cy+1.5f*density)
        lineTo(cx+3.4f*density,cy-4f*density); lineTo(cx-3.4f*density,cy-4f*density); close()
    }
    drawCircle(background,9.dp.toPx(),Offset(cx,cy))
    drawPath(shade,ink)
    val line=1.5.dp.toPx()
    drawLine(ink,pos(0f,-6.5f),pos(0f,-4f),line)
    drawLine(ink,pos(-3.4f,4.2f),pos(-4.4f,6.4f),line)
    drawLine(ink,pos(0f,4.4f),pos(0f,6.8f),line)
    drawLine(ink,pos(3.4f,4.2f),pos(4.4f,6.4f),line)
}
