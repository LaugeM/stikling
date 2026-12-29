package app.stikling.maps

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.core.rooms.*
import app.stikling.problems.Buttons
import app.stikling.problems.Label
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import kotlinx.coroutines.*
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

private typealias Paint = MapPaint
private val Paint.caption get()=when(this){Paint.Plants->R.string.map_colour_plants;Paint.Water->R.string.map_colour_watered;Paint.Light->R.string.map_colour_light;Paint.Pests->R.string.map_colour_pests}
private val Paint.note get()=when(this){Paint.Plants->R.string.map_colour_plants;Paint.Water->R.string.map_water_note;Paint.Light->R.string.map_light_note;Paint.Pests->R.string.map_pest_check_these}
private val DrawingView.caption get()=when(this){DrawingView.Angled->R.string.map_view3_d;DrawingView.Flat->R.string.map_view_flat;DrawingView.Wall->R.string.map_view_wall}
private val MapPest.caption get()=when(this){MapPest.None->R.string.map_pests_none;MapPest.Seen->R.string.map_pests_seen;MapPest.InCase->R.string.map_pests_in_case;MapPest.Checked->R.string.map_pests_checked;MapPest.ToCheck->R.string.map_pests_to_check}
private val MapWater.caption get()=when(this){MapWater.Week->R.string.map_water_week;MapWater.TwoWeeks->R.string.map_water_two_weeks;MapWater.Longer->R.string.map_water_longer;MapWater.NotLogged->R.string.map_water_not_logged}
private fun lightText(lux:Int,s:MapsSession):String {
    val n=java.text.NumberFormat.getNumberInstance(java.util.Locale.forLanguageTag(s.language))
    val value=if(s.feet)lux/10.764 else lux.toDouble()
    n.maximumFractionDigits=if(s.feet&&value<10)1 else 0
    n.roundingMode=java.math.RoundingMode.HALF_UP
    return n.format(value)+if(s.feet)" fc" else " lux"
}
@Composable private fun daysAgo(n:Int):String=when(n){
    0->stringResource(R.string.today_days_ago_today)
    1->stringResource(R.string.today_days_ago_yesterday)
    else->stringResource(R.string.today_days_ago_many,n)
}
@Composable private fun colourText(s:MapsSession,paint:Paint,overlay:MapColourBook?,item:RoomMapItem):String {
    if(overlay==null)return ""
    return when(paint){Paint.Plants->stringResource(if(item.cutting)R.string.map_cutting_info else R.string.map_plant_info)
        Paint.Water->overlay.water[item.id]?.let{w->if(w.days!=null)
            stringResource(if(w.changed)R.string.map_water_changed_ago else R.string.map_watered_ago,daysAgo(w.days!!)) else stringResource(w.group.caption)}.orEmpty()
        Paint.Pests->overlay.pests[item.id]?.takeUnless{it.mark==MapPest.None}?.let{stringResource(it.mark.caption)}.orEmpty()
        Paint.Light->overlay.light[item.at]?.let{if(it.lux!=null)stringResource(R.string.map_light_reading,lightText(it.lux!!,s),mapDate(it.day,s.language,s.dateOrder)) else stringResource(R.string.map_light_no_reading)}.orEmpty()
    }
}
@Composable
internal fun RoomMap(active:ActiveRecords, revision:Long, roomId:String, subject:String?=null, colour:String?=null, back:()->Unit,open:(MapLink)->Unit){
    var changes by rememberSaveable(active.space.id,roomId){mutableIntStateOf(0)}
    OpenMaps(active,"room|$roomId|$subject|$colour",revision+changes,false,back,stringResource(R.string.map_room_list)){session,b->
        val p=b.room(roomId)
        if(p==null)MapPage{MapBack(stringResource(R.string.map_room_list),go=back);Notice(stringResource(R.string.map_no_access));Action(stringResource(R.string.map_room_list)){open(MapLink.Place(null))}}
        else RoomView(session,b,p,roomId,subject,colour,back,open){changes++}
    }
}
@Composable
internal fun RoomView(s:MapsSession,book:MapBook,room:MapPlace,requested:String,subject:String?,colour:String?,back:()->Unit,open:(MapLink)->Unit,changed:()->Unit){
    val scene=remember(book,room){book.scene(room)}
    val items=remember(book,room){book.items.filter{book.room(it.at)?.id==room.id}}
    var selected by rememberSaveable(room.id,subject){mutableStateOf(subject?.let{id->items.find{it.id==id}?.at}?:book.canonical(requested)?.takeIf{it!=room.id})}
    var zoom by rememberSaveable(room.id){mutableStateOf(false)}
    var pickedId by rememberSaveable(room.id,subject){mutableStateOf(items.find{it.id==subject}?.id)}
    val picked=items.find{it.id==pickedId}
    var view by rememberSaveable{mutableStateOf(DrawingView.Angled)}
    var paint by rememberSaveable(colour){mutableStateOf(when(colour?.lowercase()){ "water","watered"->Paint.Water;"light"->Paint.Light;"pests"->Paint.Pests;else->Paint.Plants})}
    var turn by rememberSaveable{mutableIntStateOf(0)}
    var retry by remember{mutableIntStateOf(0)}
    var overlay by remember(book){mutableStateOf<MapColourBook?>(null)}
    var overlayError by remember(book){mutableStateOf(false)}
    var moving by rememberSaveable{mutableStateOf<String?>(null)}
    var typed by rememberSaveable{mutableStateOf("")}
    var receiptJson by rememberSaveable(s.active.space.id,room.id){mutableStateOf<String?>(null)}
    val receipt=remember(receiptJson){receiptJson?.let{Json.decodeFromString<RoomMoveReceipt>(it)}}
    var saying by rememberSaveable{mutableIntStateOf(0)}
    var name by rememberSaveable{mutableStateOf("")};var where by rememberSaveable{mutableStateOf("")}
    var error by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val editor=s.active.canEdit&&!room.left
    val day=s.clock.now().toLocalDateTime(s.zone).date
    LaunchedEffect(book,retry,day,paint!=Paint.Plants){
        if(paint!=Paint.Plants)try{overlay=withContext(Dispatchers.IO){MapColourReader(s.store,s.ctx()).load(book,room.id,day)};overlayError=false}
        catch(e:CancellationException){throw e}catch(_:Exception){overlayError=true}
    }
    fun run(action:suspend ()->Unit){
        if(busy)return;busy=true;error=false
        scope.launch{try{action()}catch(e:CancellationException){throw e}catch(_:Exception){error=true}finally{busy=false}}
    }
    fun move(item:RoomMapItem,id:String?,input:String?){run{
        val log=withContext(Dispatchers.IO){s.move(item,id,input)}
        if(log!=null){receiptJson=Json.encodeToString(log);name=item.name;where=id?.let{book.place(it)?.name}?:input.orEmpty();saying=1}
        moving=null;typed="";changed()
    }}
    fun inspect(id:String,quarantine:Boolean){run{
        withContext(Dispatchers.IO){s.inspect(id,quarantine)}
        receiptJson=null;saying=0;changed()
    }}
    fun pick(id:String){
        val item=items.find{it.id==id}
        val dest=item?.at?:id
        if(moving!=null){items.find{it.id==moving}?.takeIf{editor&&it.at!=dest}?.let{move(it,dest,null)};return}
        selected=dest;pickedId=item?.id;zoom=true
    }
    fun group(it:RoomMapItem)=when(paint){Paint.Plants->if(it.cutting)1 else 0;Paint.Light->overlay?.light?.get(it.at)?.level?:4
        Paint.Water->overlay?.water?.get(it.id)?.group?.ordinal?:3;Paint.Pests->overlay?.pests?.get(it.id)?.mark?.ordinal?:0}
    val symbols=remember(items){items.associate{it.id to it.shape}}
    val resources=androidx.compose.ui.platform.LocalContext.current.resources
    val words=remember(resources,s.language){app.stikling.problems.ProblemWords(resources)}
    fun caseName(caseId:String)=overlay?.cases?.get(caseId)?.let{n->app.stikling.core.model.Pest.entries.find{it.name==n}?.let(words::pest)}.orEmpty()
    val tiles=scene.spots.map { spot->MapTile(spot.id,spot.box,spot.z,spot.z+spot.h,items.filter{it.at==spot.id}.map{it.id to group(it)},side=spot.side,kind=spot.kind,levels=spot.levels,symbols=symbols,paint=paint,light=overlay?.light?.get(spot.id)?.level,lamp=paint==Paint.Light&&overlay?.light?.get(spot.id)?.lamps?.isNotEmpty()==true) }.toMutableList()
    val loose=items.filter{it.at==room.id}
    if(loose.isNotEmpty())tiles.add(MapTile(room.id,FloorBox(scene.w*.39,scene.d*.39,scene.w*.22,scene.d*.22),0.0,0.0,loose.map{it.id to group(it)},true,MapSide.Middle,symbols=symbols,paint=paint,light=overlay?.light?.get(room.id)?.level,lamp=paint==Paint.Light&&overlay?.light?.get(room.id)?.lamps?.isNotEmpty()==true))
    MapPage{
        MapBack(items.find { it.id == subject }?.name ?: room.name, go = back)
        Title(stringResource(R.string.map_title, room.name))
        Muted(stringResource(if (scene.guessed) R.string.map_guess else R.string.map_bar_label))
        val round = !room.left && s.active.canRound && items.isNotEmpty()
        if (editor || round) Buttons {
            if (editor) {
                val arrange = stringResource(R.string.map_arrange)
                val go = { open(MapLink.Arrange(room.id, selected?.takeUnless { it == room.id })) }
                if (!round && picked == null && moving == null) PrimaryButton(arrange, true, go)
                else Action(arrange, go = go)
            }
            if (round) {
                val label = stringResource(R.string.map_go_round_from_here)
                val go = { open(MapLink.Round(room.id, selected)) }
                if (picked == null && moving == null) PrimaryButton(label, true, go) else Action(label, go = go)
            }
        }
        Panel {
            Label(stringResource(R.string.map_colours))
            Buttons { for(mode in Paint.entries) Action(stringResource(mode.caption),mode!=paint){paint=mode} }
        }
        if(paint!=Paint.Plants) {
            if(paint==Paint.Water||paint==Paint.Light)Text(stringResource(paint.note))
            if(overlayError){Notice(stringResource(R.string.problems_app_read_failed));Action(stringResource(R.string.rooms_try_again)){retry++}}
            else if(overlay==null)LinearProgressIndicator()
            if(paint==Paint.Water && overlay!=null){for(g in MapWater.entries)Text(stringResource(g.caption));if(overlay!!.water.values.none{it.days!=null})Text(stringResource(R.string.map_water_none))}
            if(paint==Paint.Light && overlay?.light?.values?.none{it.lux!=null}==true)Text(stringResource(R.string.map_light_none))
            if(paint==Paint.Pests && overlay?.let{it.unmarked.isEmpty()&&it.pests.values.all{p->p.mark==MapPest.None}}==true)Text(stringResource(R.string.map_pests_none))
            if(paint==Paint.Pests && overlay!=null)for(id in overlay!!.unmarked)Action(stringResource(R.string.map_map_label,caseName(id),stringResource(R.string.map_pest_unmarked))){open(MapLink.Case(id))}
            if(paint==Paint.Light && overlay!=null) {
                val levels=listOf(R.string.map_light_low,R.string.map_light_medium,R.string.map_light_bright,R.string.map_light_very_bright)
                val args=listOf(listOf(2153),listOf(2153,5382),listOf(5382,10764),listOf(10764))
                for(i in levels.indices)Text(stringResource(levels[i],*args[i].map{lightText(it,s)}.toTypedArray()))
            }
        }
        val focal=tiles.firstOrNull{zoom&&it.id==selected}
        val show=if(focal==null)tiles else listOf(focal.copy(box=FloorBox(.12,.12,focal.box.width,focal.box.depth)))
        MapDrawing(focal?.let{it.box.width+.24}?:scene.w,focal?.let{it.box.depth+.24}?:scene.d,focal?.let{maxOf(.5,it.top+.3)}?:scene.h,show,view,turn,pickedId?:selected,stringResource(R.string.map_title,room.name),::pick)
        Buttons {
            for(v in DrawingView.entries)Action(stringResource(v.caption),view!=v){view=v}
            Action(stringResource(if(view==DrawingView.Wall)R.string.map_next_wall else R.string.map_turn)){turn=(turn+1)%4}
        }
        if(view==DrawingView.Wall)Notice(stringResource(listOf(MapSide.Back,MapSide.Left,MapSide.Front,MapSide.Right)[turn].caption))
        if(selected!=null)Action(stringResource(R.string.map_whole_room)){pickedId=null;selected=null;zoom=false;moving=null}
        if(book.rooms.count{!it.left}>1)Action(stringResource(R.string.map_whole_home)){open(MapLink.Home(room.id,picked?.takeUnless{it.cutting}?.id,picked?.takeIf{it.cutting}?.id))}
        if(moving!=null)Notice(stringResource(R.string.map_move_hint))
        if(saying!=0)Notice(when(saying){1->stringResource(R.string.map_moved,name,where);2->stringResource(R.string.map_moved_back,name);else->stringResource(R.string.map_moved_again,name)})
        if(receipt!=null&&editor){
            Action(stringResource(R.string.map_undo),!busy){run{
                val done=withContext(Dispatchers.IO){s.undo(receipt)}
                receiptJson=null;saying=if(done)2 else 3;changed()
            }}
            if(book.room(receipt.to)?.id!=room.id)Action(stringResource(R.string.map_show_it_there)){open(MapLink.Room(book.room(receipt.to)?.id?:receipt.to,receipt.id))}
            if(receipt.cameIn){Action(stringResource(R.string.map_quarantine),!busy){inspect(receipt.id,true)}
                Action(stringResource(R.string.map_seen_no_signs),!busy){inspect(receipt.id,false)}
                Action(stringResource(R.string.rooms_cancel),!busy){receiptJson=Json.encodeToString(receipt.copy(cameIn=false))}}
        }
        if(error)Notice(stringResource(R.string.problems_app_save_failed))
        val beingMoved=items.find{it.id==moving}
        if(beingMoved!=null&&editor) Panel {
            MapHeading(stringResource(R.string.map_move_where,beingMoved.name))
            for(dest in book.rooms.filter{!it.left})for(place in listOf(dest)+book.spots.filter{it.parent==dest.id}){
                Action(if(place==dest)dest.name else dest.name+" / "+place.name,!busy&&place.id!=beingMoved.at){move(beingMoved,place.id,null)}
            }
            OutlinedTextField(typed,{if(!busy)typed=it},Modifier.fillMaxWidth(),enabled=!busy,label={Text(stringResource(R.string.map_move_another_room))})
            PrimaryButton(stringResource(R.string.map_move),!busy&&typed.isNotBlank(),{move(beingMoved,null,typed)})
            Action(stringResource(R.string.rooms_cancel),!busy){moving=null}
        }else if(picked!=null) Panel {
            MapHeading(picked.name)
            if(paint!=Paint.Plants)Text(colourText(s,paint,overlay,picked))
            PrimaryButton(stringResource(if(picked.cutting)R.string.map_open_cutting else R.string.map_open_plant), true, {open(MapLink.Subject(picked.id,picked.cutting))})
            if(editor)Action(stringResource(R.string.map_move)){moving=picked.id;typed=""}
            Action(if(picked.at==room.id)stringResource(R.string.map_all_elsewhere) else stringResource(R.string.map_all_on_spot,book.place(picked.at.orEmpty())?.name.orEmpty())){pickedId=null}
        }
        MapHeading(stringResource(R.string.map_list_heading))
        if(items.isEmpty()&&scene.spots.isEmpty()){Text(stringResource(R.string.map_empty,room.name));Text(stringResource(R.string.map_empty_hint))}
        for(id in scene.spots.map{it.id}+listOfNotNull(room.id.takeIf{loose.isNotEmpty()})){
            val at=book.place(id)?:continue;val here=items.filter{it.at==id}
            Panel {
                Action(if(id==room.id)stringResource(R.string.map_elsewhere) else at.name){if(moving!=null)pick(id) else {selected=if(selected==id)null else id;pickedId=null}}
                Muted(stringResource(R.string.map_spot_counts,here.count{!it.cutting},here.count{it.cutting}))
                if(paint==Paint.Light)overlay?.light?.get(id)?.let{light->
                    Text(if(light.lux!=null)stringResource(R.string.map_light_reading,lightText(light.lux!!,s),mapDate(light.day,s.language,s.dateOrder))else stringResource(R.string.map_light_no_reading))
                    light.lamps.forEach{Text(stringResource(R.string.map_under_grow_light,it))}
                }
                if(paint==Paint.Pests && overlay!=null){
                    val found=here.mapNotNull{item->overlay!!.pests[item.id]?.takeIf{it.mark==MapPest.Seen}?.let{p->item.name to p.cases}}
                    for(c in found.flatMap{it.second}.distinct()){val names=found.filter{c in it.second}.joinToString(", "){it.first}
                        Action(stringResource(R.string.map_pest_seen_on,caseName(c),names)){open(MapLink.Case(c))}}
                }
                if(selected==id){if(here.isEmpty())Text(stringResource(R.string.map_nothing_here))
                    for(item in here){
                        Action(item.name){pick(item.id)}
                        if(paint!=Paint.Plants&&!(paint==Paint.Pests&&overlay?.pests?.get(item.id)?.mark==MapPest.None))Text(colourText(s,paint,overlay,item))
                        if(paint==Paint.Pests){val pest=overlay?.pests?.get(item.id);pest?.cases?.forEach{c->Action(caseName(c)){open(MapLink.Case(c))}}
                            if(s.active.canEdit&&!room.left&&pest?.mark==MapPest.ToCheck)Action(stringResource(R.string.map_seen_no_signs),!busy){inspect(item.id,false)}}
                    }
                }
            }
        }
        Action(stringResource(R.string.map_room_link)){open(MapLink.Place(room.id))}
    }
}
