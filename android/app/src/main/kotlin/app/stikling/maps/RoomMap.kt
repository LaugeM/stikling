package app.stikling.maps

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.core.rooms.*
import app.stikling.core.maps.*
import app.stikling.problems.Chips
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
private val DrawingView.caption get()=when(this){DrawingView.Angled->R.string.map_view3_d;DrawingView.Flat->R.string.map_view_flat;DrawingView.Wall->R.string.map_view_wall}
internal val MapPest.caption get()=when(this){MapPest.None->R.string.map_pests_none;MapPest.Seen->R.string.map_pests_seen;MapPest.InCase->R.string.map_pests_in_case;MapPest.Checked->R.string.map_pests_checked;MapPest.ToCheck->R.string.map_pests_to_check}
internal val MapWater.caption get()=when(this){MapWater.Week->R.string.map_water_week;MapWater.TwoWeeks->R.string.map_water_two_weeks;MapWater.Longer->R.string.map_water_longer;MapWater.NotLogged->R.string.map_water_not_logged}
internal fun lightText(lux:Int,s:MapsSession):String {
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
internal fun RoomMap(active:ActiveRecords, revision:Long, roomId:String, subject:String?=null, colour:String?=null, back:()->Unit,open:(MapLink)->Unit, openedFor:MapSubject?=null){
    var changes by rememberSaveable(active.space.id,roomId){mutableIntStateOf(0)}
    OpenMaps(active,"room|$roomId|$subject|$colour|$openedFor",revision+changes,false,back,stringResource(R.string.map_room_list)){session,b->
        val p=b.room(roomId)
        if(p==null)MapPage{MapBack(stringResource(R.string.map_room_list),go=back);Notice(stringResource(R.string.rooms_gone));Action(stringResource(R.string.map_room_list)){open(MapLink.Place(null))}}
        else RoomView(session,b,p,roomId,subject,colour,back,open,changed={changes++},openedFor=openedFor)
    }
}
@Composable
internal fun RoomView(s:MapsSession,book:MapBook,room:MapPlace,requested:String,subject:String?,colour:String?,back:()->Unit,open:(MapLink)->Unit,changed:()->Unit,openedFor:MapSubject?=null){
    val scene=remember(book,room){book.scene(room)}
    val items=remember(book,room){book.items.filter{book.room(it.at)?.id==room.id}}
    val opening = remember(book, room, subject, openedFor) {
        openedFor ?: book.legacyOpeningItem(room, subject)?.subjectKey
    }
    val initialItem = opening?.let { items.firstOrNull(it::matches) }
    val initialSpot=initialItem?.at?:book.canonical(requested)?.takeIf{it!=room.id}
    val focusSaver=remember { Saver<MapFocus,String>({ Json.encodeToString(it) }, { Json.decodeFromString<MapFocus>(it) }) }
    var focus by rememberSaveable(s.active.space.id,room.id,requested,subject,openedFor,stateSaver=focusSaver) {
        mutableStateOf(initialSpot?.let { MapFocus().pick(it,initialItem?.id,scene.spots.find { spot->spot.id==it }?.side, initialItem?.cutting) }?:MapFocus())
    }
    val selected=focus.spot; val moving=focus.moving
    val view=focus.view; val turn=focus.turn; val zoom=focus.zoomed
    val picked = focus.selectedItem(items)
    val beingMoved = picked?.takeIf { it.id == moving }
    fun wall(id:String?)=scene.spots.find{it.id==id}?.side?:MapSide.Middle
    var paint by rememberSaveable(colour){mutableStateOf(when(colour?.lowercase()){ "water","watered"->Paint.Water;"light"->Paint.Light;"pests"->Paint.Pests;else->Paint.Plants})}
    var retry by remember{mutableIntStateOf(0)}
    var typed by rememberSaveable{mutableStateOf("")}
    var receiptJson by rememberSaveable(s.active.space.id,room.id){mutableStateOf<String?>(null)}
    val receipt=remember(receiptJson){receiptJson?.let{Json.decodeFromString<RoomMoveReceipt>(it)}}
    var saying by rememberSaveable{mutableIntStateOf(0)}
    var name by rememberSaveable{mutableStateOf("")};var where by rememberSaveable{mutableStateOf("")}
    var error by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)}
    var unsaved by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val editor=s.active.canEdit&&!room.left
    val day=s.clock.now().toLocalDateTime(s.zone).date
    val read=MapColourRead.forRoom(paint,book,room.id,day,s.revision,retry)
    var overlay by remember(read){mutableStateOf<MapColourBook?>(null)}
    var overlayError by remember(read){mutableStateOf(false)}
    LaunchedEffect(read){
        if(read!=null)try{overlay=withContext(Dispatchers.IO){read.load(MapColourReader(s.store,s.ctx()))};overlayError=false}
        catch(e:CancellationException){throw e}catch(_:Exception){overlayError=true}
    }
    fun run(action:suspend ()->Unit){
        if(busy)return;busy=true;error=false;unsaved=false
        scope.launch{try{action()}catch(e:CancellationException){throw e}catch(_:Exception){error=true}finally{busy=false}}
    }
    fun move(item:RoomMapItem,id:String?,input:String?){run{
        val log=withContext(Dispatchers.IO){s.move(item,id,input)}
        if(log!=null){
            receiptJson=Json.encodeToString(log);name=item.name
            where=id?.let { target->book.place(target)?.let{place->
                place.parent?.let{book.place(it)?.name+" / "+place.name}?:place.name
            }}?:input.orEmpty()
            saying=1
            // A typed place can be new. When the latest book arrives its id resolves to the new spot or another room.
            val same=book.room(log.to)?.id
            focus=focus.follow(log.to.takeIf { same==null||same==room.id },log.id,wall(log.to),log.cutting)
        }else focus=focus.copy(moving=null)
        typed="";changed()
    }}
    fun recordInspection(saysUnsaved:Boolean=true,write:suspend ()->Int){run{
        val wrote=withContext(Dispatchers.IO){write()}
        // Remove the old actions now, even if OpenMaps' store reload is still in flight.
        overlay=null; overlayError=false; retry++
        receiptJson=null;saying=0
        // Quarantine and Checked write nothing when the plant was moved, removed or quarantined in the meantime, so say so when the question closes.
        unsaved=saysUnsaved&&wrote==0
        changed()
    }}
    fun clearMoved(){ receiptJson=null; saying=0 }
    fun pick(hit: MapHit, fromDrawing: Boolean = false) {
        val dest = hit.place
        val item = hit.subject?.let { wanted -> items.firstOrNull { it.at == dest && wanted.matches(it) } ?: return }
        if(moving!=null){
            // A slip onto the bare floor must not move a plant. "On no spot" is an explicit button.
            if(!(fromDrawing&&dest==room.id))beingMoved?.takeIf{editor&&it.at!=dest}?.let{move(it,dest,null)}
            return
        }
        if(receipt?.id!=item?.id || receipt?.cutting!=item?.cutting)clearMoved()
        focus=focus.pick(dest,item?.id,wall(dest),item?.cutting)
    }
    LaunchedEffect(book){
        val on=focus.spot
        if(on!=null&&on!=room.id&&scene.spots.none{it.id==on}) focus=focus.copy(moving=null).whole()
        else if(focus.subject!=null&&picked==null) focus=focus.copy(subject=null,subjectIsCutting=null,moving=null)
        else if(focus.zoomed&&focus.view==DrawingView.Wall&&on!=null) focus=focus.pick(on,focus.subject,wall(on),picked?.cutting)
        if(focus.moving!=null&&beingMoved==null) focus=focus.copy(moving=null)
    }
    val resources=androidx.compose.ui.platform.LocalContext.current.resources
    val cuttingWords=remember(resources,s.language){app.stikling.propagations.PropagationText(resources)}
    val words=remember(resources,s.language){app.stikling.problems.ProblemWords(resources)}
    fun caseName(caseId:String)=overlay?.cases?.get(caseId)?.let{n->app.stikling.core.model.Pest.entries.find{it.name==n}?.let(words::pest)}.orEmpty()
    val loose=items.filter{it.at==room.id}
    val floorName=stringResource(if(scene.spots.isEmpty())R.string.map_in_the_room else R.string.map_elsewhere)
    val lightTags=if(paint==Paint.Light&&zoom) overlay?.light.orEmpty().mapNotNull{(id,it)->it.lux?.let{lux->id to lightText(lux,s)}}.toMap() else emptyMap()
    val waterTags=if(paint==Paint.Water&&zoom) overlay?.water.orEmpty().mapNotNull{(id,it)->it.days?.let{d->id to stringResource(R.string.map_days_tag,d)}}.toMap() else emptyMap()
    val tiles=remember(scene,items,focus,paint,overlay,floorName,lightTags,waterTags){
        roomTiles(scene,room.id,items,floorName,focus,paint,overlay,lightTags,waterTags)
    }
    MapPage{
        MapBack(initialItem?.name ?: room.name, go = back)
        Title(stringResource(R.string.map_title, room.name))
        if (room.left) FormerRoomLine(s,room.id,book)
        else if(scene.spots.isNotEmpty()){
            if(scene.guessed)Muted(stringResource(R.string.map_guess))
            else if(scene.spots.any { it.guessed })Muted(stringResource(R.string.map_some_guessed))
        }
        val round = !room.left && s.active.canLog && items.isNotEmpty()
        if (editor || round) Buttons {
            if (editor) {
                val arrange = stringResource(R.string.map_arrange)
                val go = { open(MapLink.Arrange(room.id, selected?.takeUnless { it == room.id })) }
                if (!round && picked == null && moving == null) PrimaryButton(arrange, true, go)
                else Action(arrange, go = go)
            }
            if (round) {
                val label = stringResource(R.string.rooms_go_round)
                val go = { open(MapLink.Round(room.id, null)) }
                if (picked == null && moving == null) PrimaryButton(label, true, go) else Action(label, go = go)
            }
        }
        Panel {
            Label(stringResource(R.string.map_colours))
            Chips(Paint.entries.map { it to stringResource(it.caption) }, { it==paint }, { paint=it })
        }
        if(paint!=Paint.Plants && (scene.spots.isNotEmpty()||loose.isNotEmpty())) {
            if(overlayError){Notice(stringResource(R.string.problems_app_read_failed));Action(stringResource(R.string.rooms_try_again)){retry++}}
            else overlay?.let { MapKey(paint,it,scene,s,::caseName){id->open(MapLink.Case(id))} }?:LinearProgressIndicator()
        }
        val focal=tiles.firstOrNull{zoom&&it.id==selected}
        val show=if(focal==null)tiles else listOf(focal.shifted(.12-focal.box.x,.12-focal.box.y))
        MapDrawing(focal?.let{it.box.width+.24}?:scene.w,focal?.let{it.box.depth+.24}?:scene.d,focal?.let{maxOf(.5,it.top+.3)}?:scene.h,
            show,view,turn,selected?.let { MapHit(it, picked?.subjectKey) },stringResource(R.string.map_title,room.name),floorPaint=paint,floorLight=overlay?.light?.get(room.id)?.level){pick(it,true)}
        Chips(DrawingView.entries.map { it to stringResource(it.caption) }, { it==view }, { if(view!=it)focus=focus.look(it,wall(selected).takeIf { selected!=null }) })
        Action(stringResource(if(view==DrawingView.Wall)R.string.map_next_wall else R.string.map_turn)){focus=focus.rotate()}
        if(view==DrawingView.Wall&&!zoom)Notice(stringResource(listOf(MapSide.Back,MapSide.Left,MapSide.Front,MapSide.Right)[turn].caption))
        if(zoom)Action(stringResource(R.string.map_whole_room)){focus=focus.whole();clearMoved()}
        book.wholeHomeFrom(room, opening, focus)?.let { home ->
            Action(stringResource(R.string.map_whole_home)) { open(home) }
        }
        if(moving!=null)Notice(stringResource(R.string.map_move_hint))
        if(saying!=0)Notice(when(saying){1->stringResource(R.string.map_moved,name,where);2->stringResource(R.string.map_moved_back,name);else->stringResource(R.string.map_moved_again,name)})
        if(receipt!=null&&editor){
            Action(stringResource(R.string.map_undo),!busy){run{
                val done=withContext(Dispatchers.IO){s.undo(receipt)}
                receiptJson=null;saying=if(done)2 else 3
                if(done)focus=focus.follow(receipt.from?.takeIf{book.room(it)?.id==room.id},receipt.id,wall(receipt.from),receipt.cutting)
                changed()
            }}
            if(book.room(receipt.to)?.id!=room.id)Action(stringResource(R.string.map_show_it_there)){open(MapLink.Room(book.room(receipt.to)?.id?:receipt.to, MapSubject(receipt.id,receipt.cutting)))}
            if(receipt.cameIn){Notice(stringResource(R.string.map_came_in,name))
                Action(stringResource(R.string.map_quarantine),!busy){recordInspection { s.inspect(receipt.id,true) }}
                Action(stringResource(R.string.map_seen_no_signs),!busy){recordInspection { s.inspect(receipt.id,false) }}
                Action(stringResource(R.string.map_not_now),!busy){receiptJson=Json.encodeToString(receipt.copy(cameIn=false))}}
        }
        if(unsaved)Notice(stringResource(R.string.map_inspect_nothing_saved))
        if(error)Notice(stringResource(R.string.problems_app_save_failed))
        if(beingMoved!=null&&editor) Panel {
            MapHeading(stringResource(R.string.map_move_where,beingMoved.name))
            for(dest in book.rooms.filter{!it.left})for(place in book.spots.filter{it.parent==dest.id}+dest){
                val title=when {
                    place.id==room.id -> stringResource(R.string.map_move_no_spot)
                    place.parent==room.id || place==dest -> place.name
                    else -> dest.name+" / "+place.name
                }
                if(place.id==beingMoved.at)Muted(stringResource(R.string.map_map_label,title,stringResource(R.string.map_move_here_now)))
                else Action(title,!busy){move(beingMoved,place.id,null)}
            }
            OutlinedTextField(typed,{if(!busy)typed=it},Modifier.fillMaxWidth(),enabled=!busy,label={Text(stringResource(R.string.map_move_another_room))})
            PrimaryButton(stringResource(R.string.map_move),!busy&&typed.isNotBlank(),{move(beingMoved,null,typed)})
            Action(stringResource(R.string.rooms_cancel),!busy){focus=focus.copy(moving=null)}
        }else if(picked!=null) Panel {
            MapHeading(picked.name)
            picked.botanical?.let { Muted(it) }
            picked.stage?.let { Muted(cuttingWords.stage(it,picked.seed)) }
            Muted(if(picked.at==room.id) floorName else book.place(picked.at.orEmpty())?.name.orEmpty())
            if(paint!=Paint.Plants)Text(colourText(s,paint,overlay,picked))
            PrimaryButton(stringResource(if(picked.cutting)R.string.map_open_cutting else R.string.map_open_plant), true, {open(MapLink.Subject(picked.id,picked.cutting))})
            if(editor)Action(stringResource(R.string.map_move)){clearMoved();focus=focus.startMove();typed=""}
            if(items.count { it.at==picked.at }>1) Action(if(picked.at==room.id)stringResource(R.string.map_all_elsewhere) else stringResource(R.string.map_all_on_spot,book.place(picked.at.orEmpty())?.name.orEmpty())){focus=focus.copy(subject=null,subjectIsCutting=null)}
        }
        MapHeading(stringResource(R.string.map_list_heading))
        if(items.isEmpty()&&scene.spots.isEmpty()){Text(stringResource(R.string.map_empty,room.name));Text(stringResource(R.string.map_empty_hint))}
        for(id in scene.spots.map{it.id}+listOfNotNull(room.id.takeIf{loose.isNotEmpty()})){
            val at=book.place(id)?:continue;val here=items.filter{it.at==id}
            Panel {
                Action(if(id==room.id)floorName else at.name){if(moving==null&&selected==id){focus=focus.whole();clearMoved()}else pick(MapHit(id))}
                Muted(mapHeld(here))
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
                        Action(item.name){pick(MapHit(id, item.subjectKey))}
                        item.stage?.let { Muted(cuttingWords.stage(it,item.seed)) }
                        if(paint!=Paint.Plants&&!(paint==Paint.Pests&&overlay?.pests?.get(item.id)?.mark==MapPest.None))Text(colourText(s,paint,overlay,item))
                        if(paint==Paint.Pests){val pest=overlay?.pests?.get(item.id);pest?.cases?.forEach{c->Action(caseName(c)){open(MapLink.Case(c))}}
                            if(s.active.canEdit&&!room.left&&pest?.mark==MapPest.ToCheck)Action(stringResource(R.string.map_seen_no_signs),!busy){recordInspection(saysUnsaved=false) { s.checkNeighbour(room.id,item.id) }}}
                    }
                    if(round && id!=room.id && here.isNotEmpty())
                        Action(stringResource(R.string.map_go_round_from_here)){open(MapLink.Round(room.id,id))}
                }
            }
        }
        if(scene.spots.isEmpty() && items.isNotEmpty()) Muted(stringResource(R.string.map_no_spots))
        Action(stringResource(R.string.map_room_link)){open(MapLink.Place(room.id))}
    }
}

/** Only an archived room needs this one indexed lookup: MapBook otherwise only needs the yes/no flag. */
@Composable
private fun FormerRoomLine(s:MapsSession,id:String,book:MapBook){
    var retry by remember { mutableIntStateOf(0) }
    var day by remember(book){ mutableStateOf<String?>(null) }
    var failed by remember(book){ mutableStateOf(false) }
    LaunchedEffect(s,id,book,retry){
        try {
            val left=withContext(Dispatchers.IO){
                val row=s.store.find(app.stikling.core.storage.RecordKey(s.active.space,"places",id))
                row?.let { app.stikling.core.model.RecordReader(s.zone).decode<app.stikling.core.model.Place>(it.data)?.leftOn?.toString() }
            }
            day=left;failed=false
        } catch(e:CancellationException){throw e} catch(_:Exception){failed=true}
    }
    day?.let { Muted(stringResource(R.string.map_before_move,mapDate(it,s.language,s.dateOrder))) }
    if(failed){Notice(stringResource(R.string.problems_app_read_failed));Action(stringResource(R.string.rooms_try_again)){retry++}}
}
