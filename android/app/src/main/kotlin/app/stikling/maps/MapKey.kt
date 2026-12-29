package app.stikling.maps

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.maps.*
import app.stikling.core.rooms.*
import app.stikling.problems.Label
import app.stikling.problems.Muted
import app.stikling.problems.Panel

/** RoomText.Held omits a zero term; an empty place doesn't read as two zero counts. */
@Composable
internal fun mapHeld(items: List<RoomMapItem>): String {
    val plants = items.count { !it.cutting }
    val cuttings = items.size - plants
    if (items.isEmpty()) return stringResource(R.string.rooms_empty_place)
    val plantText = pluralStringResource(R.plurals.rooms_plants, plants, plants)
    val cuttingText = pluralStringResource(R.plurals.rooms_propagations, cuttings, cuttings)
    return when {
        cuttings == 0 -> plantText
        plants == 0 -> cuttingText
        else -> stringResource(R.string.rooms_plants_and_propagations, plantText, cuttingText)
    }
}

private val waterDay = listOf(Color(0xff1f5f94), Color(0xff5b96c4), Color(0xffa7c8e4))
private val waterNight = listOf(Color(0xff8cc8f5), Color(0xff4f8fc0), Color(0xff38678a))
private val lightDay = listOf(Color(0xff7d8a80), Color(0xffa9b08f), Color(0xffdccb7a), Color(0xfff6dd6a))
private val lightNight = listOf(Color(0xff414c45), Color(0xff6c7258), Color(0xffb8a64f), Color(0xfff2d659))
internal fun waterColour(dark:Boolean, group:Int)=(if(dark)waterNight else waterDay).getOrNull(group)?:Color.Transparent
internal fun lightColour(dark:Boolean, level:Int?)=level?.let { (if(dark)lightNight else lightDay).getOrNull(it) }?:Color.Transparent

/** The drawing and key use the same non-colour signs: bug, solid ring, tick or dashed ring. */
internal fun DrawScope.pestSign(mark:MapPest, at:Offset, radius:Float, edge:Color, soft:Color) {
    val width = (radius*.2f).coerceAtLeast(1f)
    val dash = if(mark==MapPest.InCase) PathEffect.dashPathEffect(floatArrayOf(width*2,width*1.5f)) else null
    if(mark==MapPest.None)return
    if(mark==MapPest.ToCheck) drawCircle(soft,radius,at)
    drawCircle(edge,radius,at,style=Stroke(width=width,pathEffect=dash))
    if(mark==MapPest.Checked) {
        drawLine(edge,at+Offset(-radius*.55f,0f),at+Offset(-radius*.15f,radius*.35f),width)
        drawLine(edge,at+Offset(-radius*.15f,radius*.35f),at+Offset(radius*.55f,-radius*.4f),width)
    } else if(mark==MapPest.Seen) {
        drawCircle(edge,radius*.31f,at)
        drawCircle(edge,radius*.18f,at+Offset(0f,-radius*.45f))
        for(sign in listOf(-1f,1f)) for(y in listOf(-.24f,.24f))
            drawLine(edge,at+Offset(sign*radius*.2f,y*radius),at+Offset(sign*radius*.57f,y*radius*1.6f),width*.7f)
    }
}

@Composable
private fun Swatch(mode:MapPaint,index:Int,word:String) {
    val palette=MaterialTheme.colorScheme
    val dark=palette.surface.luminance()<.5f
    Row(Modifier.testTag("map-key-$mode-$index"),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Canvas(Modifier.size(20.dp)) {
            val edge=1.5.dp.toPx()
            when(mode) {
                MapPaint.Water -> {
                    val leaf=Path().apply { moveTo(edge,edge)
                        quadraticTo(size.width-edge,edge,size.width-edge,size.height-edge)
                        quadraticTo(edge,size.height-edge,edge,edge); close() }
                    drawPath(leaf,waterColour(dark,index))
                    drawPath(leaf,palette.outline,style=Stroke(edge))
                }
                MapPaint.Light -> {
                    val at=Offset(edge,edge);val box=Size(size.width-2*edge,size.height-2*edge)
                    drawRect(lightColour(dark,index),at,box)
                    val dash=if(index==4)PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(),2.dp.toPx()))else null
                    drawRect(palette.outline,at,box,style=Stroke(edge,pathEffect=dash))
                }
                MapPaint.Pests -> {
                    val mark=MapPest.entries[index]
                    pestSign(mark,center,size.minDimension*.42f,if(mark==MapPest.Checked)palette.outline else palette.error,palette.errorContainer)
                }
                MapPaint.Plants -> Unit
            }
        }
        Text(word)
    }
}

@Composable
internal fun MapKey(mode:MapPaint,book:MapColourBook,scene:RoomGeometry,session:MapsSession,caseName:(String)->String,open:(String)->Unit) {
    Panel {
        Label(stringResource(R.string.map_key_label))
        when(mode) {
            MapPaint.Water -> if(book.water.values.none { it.days!=null }) Muted(stringResource(R.string.map_water_none))
            else {
                val used=book.water.values.map { it.group }.toSet()
                for(group in MapWater.entries.filter { it in used })
                    Swatch(mode,group.ordinal,stringResource(group.caption))
                Muted(stringResource(R.string.map_water_note))
            }
            MapPaint.Light -> if(book.light.values.none { it.lux!=null }) Muted(stringResource(R.string.map_light_none))
            else {
                val levels=book.light.values.mapNotNull { it.level }.toSet()
                val cuts=listOf(2153,5382,10764).map { lightText(it,session) }
                for(level in levels.sorted()) {
                    val word=when(level) {
                        0->stringResource(R.string.map_light_low,cuts[0])
                        1->stringResource(R.string.map_light_medium,cuts[0],cuts[1])
                        2->stringResource(R.string.map_light_bright,cuts[1],cuts[2])
                        else->stringResource(R.string.map_light_very_bright,cuts[2])
                    }
                    Swatch(mode,level,word)
                }
                if(scene.spots.any { book.light[it.id]?.lux==null })
                    Swatch(mode,4,stringResource(R.string.map_light_no_reading))
                Muted(stringResource(R.string.map_light_note))
            }
            MapPaint.Pests -> {
                val used=book.pests.values.map { it.mark }.filter { it!=MapPest.None }.toSet()
                if(used.isEmpty()&&book.unmarked.isEmpty())Muted(stringResource(R.string.map_pests_none))
                for(mark in MapPest.entries.filter { it in used })
                    Swatch(mode,mark.ordinal,stringResource(mark.caption))
                for(id in book.unmarked)Action(stringResource(R.string.map_map_label,caseName(id),stringResource(R.string.map_pest_unmarked))) { open(id) }
            }
            MapPaint.Plants -> Unit
        }
    }
}
