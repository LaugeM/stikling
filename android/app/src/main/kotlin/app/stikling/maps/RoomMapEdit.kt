package app.stikling.maps

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.core.rooms.*
import app.stikling.problems.Buttons
import app.stikling.problems.Label
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.Title
import kotlin.math.*
import kotlinx.serialization.json.*

internal val MapSide.caption get()=when(this){MapSide.Back->R.string.map_wall_back;MapSide.Left->R.string.map_wall_left;MapSide.Right->R.string.map_wall_right;MapSide.Front->R.string.map_wall_front;MapSide.Middle->R.string.map_wall_middle}
internal val Furniture.caption get()=when(this){Furniture.Windowsill->R.string.map_kind_windowsill;Furniture.StandingShelf->R.string.map_kind_standing_shelf;Furniture.WallShelf->R.string.map_kind_wall_shelf;Furniture.Hanging->R.string.map_kind_hanging;Furniture.Table->R.string.map_kind_table;Furniture.Floor->R.string.map_kind_floor;Furniture.RaisedBed->R.string.map_kind_raised_bed}
private val MapScale.caption get()=when(this){MapScale.Small->R.string.map_size_small;MapScale.Medium->R.string.map_size_medium;MapScale.Large->R.string.map_size_large}

@Composable
internal fun RoomMapEdit(active:ActiveRecords,roomId:String,spotId:String?=null,back:()->Unit,open:(MapLink)->Unit)=
    OpenMaps(active,"arrange|$roomId|$spotId",0,true,back,stringResource(R.string.map_show_map)){session,book->
        val p=book.room(roomId)
        var badFields by rememberSaveable(roomId){mutableStateOf(emptyList<String>())}
        if(p==null||p.left) MapPage{MapBack(p?.let { stringResource(R.string.map_title,it.name) } ?: stringResource(R.string.map_room_list),go=back);Notice(stringResource(R.string.map_no_access))}
        else MapEditor(session,book,p.id,back,badFields.isNotEmpty()){form,enabled,edit,ask->
            var selected by rememberSaveable(p.id){mutableStateOf(spotId?:book.canonical(roomId)?.takeIf{it!=p.id})}
            val scene=remember(book,form,p){book.scene(p,form.draft)}
            val spot=scene.spots.find{it.id==selected}
            val target=spot?.id?:p.id
            fun valid(k:String,ok:Boolean){badFields=if(ok)badFields-k else (badFields+k).distinct()}
            fun set(fields:Map<String,JsonElement>){if(enabled)edit(form.replace(target,fields))}
            fun number(field:String,n:Double)=set(mapOf(field to JsonPrimitive(n)))
            fun xy(x:Double,y:Double)=mapOf("x" to JsonPrimitive(round(x*1e6)/1e6),"y" to JsonPrimitive(round(y*1e6)/1e6))
            fun place(side:MapSide,at:Double){val(x,y)=MapGeometry.shares(side,at);set(xy(x,y)+("wall" to JsonPrimitive(side.name)))}
            Title(stringResource(R.string.map_edit_title,p.name))
            Muted(stringResource(R.string.map_choose_place))
            MapDrawing(scene.w,scene.d,scene.h,scene.spots.map { MapTile(it.id,it.box,it.z,it.z+it.h,side=it.side,kind=it.kind) },
                DrawingView.Angled,0,selected,stringResource(R.string.map_choose_label)){if(enabled&&badFields.isEmpty())selected=it}
            Panel {
                Label(stringResource(R.string.map_choose_label))
                Buttons {
                    Action(stringResource(R.string.map_the_room),enabled&&badFields.isEmpty()){selected=null}
                    for(item in scene.spots)Action(item.name,enabled&&badFields.isEmpty()){selected=item.id}
                }
            }
            if(spot==null) Panel {
                MapHeading(stringResource(R.string.map_room_size))
                Buttons {
                    for(scale in MapScale.entries)Action(stringResource(scale.caption),enabled){badFields=emptyList();val(w,d)=MapGeometry.size(scale);set(mapOf("width" to JsonPrimitive(w),"depth" to JsonPrimitive(d)))}
                }
                var exact by rememberSaveable(p.id){mutableStateOf(false)}
                Action(stringResource(R.string.map_exact),enabled&&badFields.isEmpty()){exact=!exact}
                val unit=stringResource(if(session.feet)R.string.map_unit_ft else R.string.map_unit_m)
                fun length(n:Double)=formatLength(n,session.feet,session.language)+" "+unit
                Notice(stringResource(R.string.map_exact_summary,length(scene.w),length(scene.d),length(scene.h)))
                if(exact){MeasureField(R.string.map_width,scene.w,1.0,20.0,enabled,session,{valid("width",it)}){number("width",it)}
                    MeasureField(R.string.map_depth,scene.d,1.0,20.0,enabled,session,{valid("depth",it)}){number("depth",it)}
                    MeasureField(R.string.map_wall_height,scene.h,1.8,6.0,enabled,session,{valid("height",it)}){number("height",it)}}
                if(scene.spots.isEmpty()){Text(stringResource(R.string.map_no_spots));Action(stringResource(R.string.map_room_link),enabled){ask{open(MapLink.Place(p.id))}}}
            }else Panel {
                MapHeading(spot.name)
                Notice(stringResource(R.string.map_map_label,stringResource(spot.kind.caption),stringResource(spot.side.caption)))
                fun preset(k:Furniture,scale:MapScale,kindChanged:Boolean){
                    val v=MapGeometry.measures(k,scale)
                    val f=mutableMapOf<String,JsonElement>("width" to JsonPrimitive(v.width),"depth" to JsonPrimitive(v.depth),
                        "height" to if(k in listOf(Furniture.Floor,Furniture.Hanging)) JsonNull else JsonPrimitive(v.height))
                    if(kindChanged){f["kind"]=JsonPrimitive(k.name);f["levels"]=if(k==Furniture.StandingShelf) JsonPrimitive(v.levels) else JsonNull
                        f["raised"]=if(k in listOf(Furniture.Windowsill,Furniture.WallShelf,Furniture.Hanging))JsonPrimitive(v.raised)else JsonNull}
                    set(f)
                }
                Label(stringResource(R.string.map_kind))
                Buttons {
                    for(k in Furniture.entries)Action(stringResource(k.caption),enabled&&k!=spot.kind){
                        val scale=MapScale.entries.firstOrNull{abs(MapGeometry.measures(spot.kind,it).width-spot.w)<.005}?:MapScale.Medium
                        preset(k,scale,true)
                    }
                }
                Label(stringResource(R.string.map_where))
                Buttons {
                    for(side in MapSide.entries)Action(stringResource(side.caption),enabled&&spot.side!=side){
                        place(side,if(side==MapSide.Middle||spot.side==MapSide.Middle).5 else MapGeometry.along(spot))}
                }
                val along=MapGeometry.along(spot);val middle=spot.side==MapSide.Middle
                val free=if(spot.side in listOf(MapSide.Left,MapSide.Right))scene.d-spot.box.depth else scene.w-spot.box.width
                if(!middle){
                    Label(stringResource(R.string.map_along))
                    for((value,id) in listOf(0.0 to R.string.map_along_left,.5 to R.string.map_along_centre,1.0 to R.string.map_along_right))
                        Action(stringResource(id),enabled&&abs(value-along)>1e-6){place(spot.side,value)}
                }
                Label(stringResource(R.string.map_nudge))
                Buttons {
                    for((n,id) in listOf(-1 to R.string.map_nudge_left,1 to R.string.map_nudge_right)){
                        val next=MapGeometry.nudged(if(middle)spot.sx else along,n,free)
                        Action(stringResource(id),enabled&&next!=(if(middle)spot.sx else along)){if(middle)set(xy(next,spot.sy))else place(spot.side,next)}}
                    if(middle)for((n,id) in listOf(-1 to R.string.map_nudge_farther,1 to R.string.map_nudge_closer)){
                        val next=MapGeometry.nudged(spot.sy,n,scene.d-spot.box.depth)
                        Action(stringResource(id),enabled&&next!=spot.sy){set(xy(spot.sx,next))}}
                }
                Notice(stringResource(R.string.map_position,round(spot.box.x*100)/100,round(spot.box.y*100)/100))
                Label(stringResource(R.string.map_spot_size))
                for(scale in MapScale.entries)Action(stringResource(scale.caption),enabled){preset(spot.kind,scale,false)}
                if(spot.kind in setOf(Furniture.Hanging,Furniture.WallShelf)){
                    Label(stringResource(R.string.map_how_high));val high=max(.1,scene.h-.2-spot.h)
                    for((label,value) in listOf(R.string.map_height_low to scene.h*.35,R.string.map_height_middle to scene.h*.55,
                        R.string.map_height_high to scene.h*.75,R.string.map_lower to spot.z-.1,R.string.map_higher to spot.z+.1)){
                        val next=(round(value*100)/100).coerceIn(.1,high)
                        Action(stringResource(label),enabled&&abs(spot.z-next)>.0005){number("raised",next)}
                    }
                }
                if(spot.kind==Furniture.StandingShelf){
                    Notice(stringResource(R.string.map_map_label,stringResource(R.string.map_levels),spot.levels))
                    Action(stringResource(R.string.map_levels_fewer),enabled&&spot.levels>1){set(mapOf("levels" to JsonPrimitive(spot.levels-1)))}
                    Action(stringResource(R.string.map_levels_more),enabled&&spot.levels<8){set(mapOf("levels" to JsonPrimitive(spot.levels+1)))}
                }
            }
        }
    }

private fun formatLength(n:Double,feet:Boolean,language:String):String {
    val value=if(feet) n/.3048 else n
    val nf=java.text.NumberFormat.getNumberInstance(java.util.Locale.forLanguageTag(language))
    nf.maximumFractionDigits=2; nf.isGroupingUsed=false
    return nf.format(value)
}

@Composable
private fun MeasureField(label:Int,n:Double,min:Double,max:Double,enabled:Boolean,session:MapsSession,valid:(Boolean)->Unit,on:(Double)->Unit){
    var typed by rememberSaveable(label){mutableStateOf(formatLength(n,session.feet,session.language))}
    var last by rememberSaveable(label){mutableDoubleStateOf(n)}
    LaunchedEffect(n){if(n!=last){typed=formatLength(n,session.feet,session.language);last=n;valid(true)}}
    val factor=if(session.feet).3048 else 1.0
    fun parsed(t:String)=if(t==formatLength(n,session.feet,session.language))n else t.replace(',','.').toDoubleOrNull()?.let{it*factor}?.takeIf{it.isFinite()&&it>=min-.000001&&it<=max+.000001}
    val unit=stringResource(if(session.feet)R.string.map_unit_ft else R.string.map_unit_m)
    OutlinedTextField(typed,{t->if(enabled){typed=t;val value=parsed(t);valid(value!=null)
        if(value!=null){last=round(value.coerceIn(min,max)*1000)/1000;on(last)}}},Modifier.fillMaxWidth(),enabled=enabled,
        label={Text(stringResource(label,unit))},singleLine=true,isError=parsed(typed)==null)
    if(parsed(typed)==null)Text(stringResource(R.string.map_numeric_range,formatLength(min,session.feet,session.language),formatLength(max,session.feet,session.language),unit))
}
