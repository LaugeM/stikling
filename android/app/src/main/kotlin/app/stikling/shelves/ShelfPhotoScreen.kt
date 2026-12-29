package app.stikling.shelves

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clipToBounds
import app.stikling.core.model.PropagationStage
import app.stikling.propagations.PropagationText
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.stikling.*
import app.stikling.R
import app.stikling.core.shelves.*
import app.stikling.core.sync.PhotoSize
import app.stikling.readings.*
import java.util.UUID
import kotlin.math.roundToInt

@Composable internal fun ShelfImage(s:RoomsSession,pic:ShelfPicture,label:String,size:PhotoSize,revision:Long){
    val app=LocalContext.current.applicationContext as StiklingApplication
    val cache=rememberPhotoCache()
    val image by produceState<ImageBitmap?>(null,s.space,pic.id,revision){
        val max=if(size==PhotoSize.Full)1600 else 448
        value=cache.decodeMedia(app.media,s.space,pic.id,size,max) ?: if(size==PhotoSize.Full)
            cache.decodeMedia(app.media,s.space,pic.id,PhotoSize.Thumbnail,max) else null
    }
    val shape=Modifier.fillMaxWidth().aspectRatio(pic.aspect.toFloat())
    val picture=image
    if(picture!=null) Image(picture,label,shape,contentScale=ContentScale.Fit)
    else Box(shape,contentAlignment=Alignment.Center){Text(stringResource(R.string.stocktake_no_photo))}
}

/** From a tile, room or plant; the caller handles the resolved web backlink and subject route. */
@Composable
internal fun ShelfPhotoScreen(collection:CollectionView,photoId:String,onBack:(ShelfBack)->Unit,
    openSubject:(ShelfSubject)->Unit,markSubject:String?=null,fromRoom:Boolean=false,marking:Boolean=false){
    var back by remember(photoId,markSubject,fromRoom){mutableStateOf<ShelfBack>(ShelfBack.List)}
    RoomsHost(collection,"shelf-photo:"+photoId+":"+markSubject+":"+fromRoom,{onBack(back)}){s,a,lang->
        Snapshot(s,collection.revision,a.refresh,lang,{s.shelfView(lang)}){pages->
            val (model,dates)=pages ?: return@Snapshot
            val page=model.detail(photoId,markSubject,fromRoom,marking)
            if(page==null){Text(stringResource(R.string.shelf_photos_gone)); return@Snapshot}
            SideEffect {back=page.back}
            val title=page.placeName ?: stringResource(R.string.shelf_photos_place_removed)
            Heading(title);Text(dates.day(page.photo.day))
            var markMode by rememberSaveable {mutableStateOf(page.startMarking)}
            var names by rememberSaveable {mutableStateOf(false)}
            var selected by rememberSaveable {mutableStateOf(page.openMarkId)}
            var x by rememberSaveable {mutableDoubleStateOf(.5)};var y by rememberSaveable {mutableDoubleStateOf(.5)}
            var picking by rememberSaveable {mutableStateOf(false)};var markId by rememberSaveable {mutableStateOf("")}
            var search by rememberSaveable {mutableStateOf("")};var deletion by rememberSaveable {mutableStateOf(false)}
            LaunchedEffect(markId,page.dots,picking) {
                if(picking && page.dots.any {it.id==markId}) {selected=markId;picking=false}
            }
            fun pick(p:ShelfPoint){if(!page.mayEdit||!markMode||a.busy)return;x=p.x;y=p.y;picking=true;search="";markId=UUID.randomUUID().toString()}
            val label=stringResource(R.string.shelf_photos_photo_alt,title)
            val accessible=stringResource(R.string.shelf_photos_mark_keys_label)
            BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(page.photo.aspect.toFloat()).clipToBounds()
                .pointerInput(markMode,page.mayEdit){detectTapGestures{pt->if(!markMode)selected=null else ShelfPoint.fromTap(pt.x.toDouble(),pt.y.toDouble(),
                    0.0,0.0,size.width.toDouble(),size.height.toDouble())?.let(::pick)}}
                .onPreviewKeyEvent { e->
                    if(a.busy || !markMode||e.type!=KeyEventType.KeyDown)false else {
                        val arrow=when(e.key){Key.DirectionLeft->ShelfArrow.Left;Key.DirectionRight->ShelfArrow.Right;Key.DirectionUp->ShelfArrow.Up;Key.DirectionDown->ShelfArrow.Down;else->null}
                        when {arrow!=null->{val p=ShelfPoint(x,y).moved(arrow,e.isShiftPressed);x=p.x;y=p.y;true}
                            e.key==Key.Enter->{pick(ShelfPoint(x,y));true};else->false}
                    }
                }.focusable(enabled=markMode).semantics {if(markMode)contentDescription=accessible}) {
                ShelfImage(s,page.photo,label,PhotoSize.Full,collection.revision)
                val w=constraints.maxWidth;val h=constraints.maxHeight
                Canvas(Modifier.matchParentSize()){
                    for(dot in page.dots) {
                        val at=Offset((size.width*dot.point.x).toFloat(),(size.height*dot.point.y).toFloat())
                        val opacity=if(dot.faded) .6f else 1f
                        drawCircle(Color.Black.copy(alpha=opacity),8.dp.toPx(),at)
                        drawCircle(Color.White.copy(alpha=opacity),5.dp.toPx(),at)
                    }
                }
                for(dot in page.dots){
                    val nm=dot.subject.name
                    val left=(w*dot.point.x).roundToInt();val top=(h*dot.point.y).roundToInt()
                    TextButton(onClick={selected=if(selected==dot.id)null else dot.id},
                        modifier=Modifier.offset{IntOffset((left-24.dp.roundToPx()).coerceIn(0,(w-48.dp.roundToPx()).coerceAtLeast(0)),
                            (top-24.dp.roundToPx()).coerceIn(0,(h-48.dp.roundToPx()).coerceAtLeast(0)))}
                            .semantics{contentDescription=nm}){
                        Text(if(names||selected==dot.id)nm else "",style=MaterialTheme.typography.labelLarge)
                    }
                }
                if(markMode)Text("+",Modifier.offset {IntOffset((w*x).roundToInt().coerceIn(0,w),(h*y).roundToInt().coerceIn(0,h))})
            }
            TextButton(onClick={names=!names},modifier=Modifier.semantics{toggleableState=androidx.compose.ui.state.ToggleableState(names)}){Text(stringResource(R.string.shelf_photos_show_names))}
            val d=page.dots.firstOrNull{it.id==selected}
            if(d!=null){Text(d.subject.name)
                if(markMode&&page.mayEdit)TextButton(enabled=!a.busy,onClick={a.run(done={selected=null}){s.unmark(photoId,d.id)}}){Text(stringResource(R.string.r7_labelremove))}
                else TextButton(onClick={openSubject(d.subject)}){Text(stringResource(R.string.r7_labelopen))}
            }
            if(page.mayEdit){
                TextButton(onClick={markMode=!markMode;picking=false},enabled=!a.busy,
                    modifier=Modifier.semantics{toggleableState=androidx.compose.ui.state.ToggleableState(markMode)}){Text(stringResource(R.string.shelf_photos_mark_plants))}
                if(markMode){
                    Text(stringResource(R.string.shelf_photos_mark_hint))
                    if(!picking){ // Native adjustable controls are usable without pointing at an image.
                        Text("X: "+(x*100).roundToInt()+" %");Slider(x.toFloat(),{if(!a.busy)x=it.toDouble()},enabled=!a.busy,modifier=Modifier.semantics{contentDescription="X"})
                        Text("Y: "+(y*100).roundToInt()+" %");Slider(y.toFloat(),{if(!a.busy)y=it.toDouble()},enabled=!a.busy,modifier=Modifier.semantics{contentDescription="Y"})
                        Button(onClick={pick(ShelfPoint(x,y))},enabled=!a.busy){Text(stringResource(R.string.shelf_photos_pick_title))}
                    } else {
                        Heading(stringResource(R.string.shelf_photos_pick_title))
                        OutlinedTextField(search,{if(!a.busy)search=it},enabled=!a.busy,label={Text(stringResource(R.string.shelf_photos_pick_search))},modifier=Modifier.fillMaxWidth())
                        val choices=model.picks(photoId,search)
                        if(choices.items.isEmpty())Text(stringResource(R.string.shelf_photos_pick_none))
                        choices.items.forEach {subject->TextButton(enabled=!a.busy,onClick={
                            val reserve=markId;val point=ShelfPoint(x,y)
                            a.run(done={selected=reserve;picking=false}){s.mark(reserve,photoId,subject,point)}
                        }){Text(subject.name)}}
                        if(choices.hasMore)Text(stringResource(R.string.shelf_photos_pick_more,choices.items.size))
                        TextButton(onClick={picking=false},enabled=!a.busy){Text(stringResource(R.string.r7_cancel))}
                    }
                }
            }
            Heading(stringResource(R.string.shelf_photos_marked_heading))
            if(page.listed.isEmpty()){Text(stringResource(R.string.shelf_photos_none_marked));Text(stringResource(R.string.shelf_photos_none_marked_hint))}
            page.listed.forEach {dot->TextButton(onClick={selected=dot.id;openSubject(dot.subject)}){Column{Text(dot.subject.name)
                if(dot.faded) Text(fadedLabel(dot.subject))}}}
            if(page.mayEdit)TextButton(onClick={deletion=true},enabled=!a.busy){Text(stringResource(R.string.shelf_photos_delete_photo))}
            if(deletion)AlertDialog(onDismissRequest={deletion=false},text={Text(stringResource(R.string.shelf_photos_delete_confirm))},
                confirmButton={TextButton(enabled=!a.busy,onClick={
                    a.run(done={deletion=false;onBack(page.back)}){s.removePicture(photoId)}
                }){Text(stringResource(R.string.r7_remove))}},
                dismissButton={TextButton(onClick={deletion=false}){Text(stringResource(R.string.r7_cancel))}})
        }
    }
}

@Composable private fun fadedLabel(s:ShelfSubject):String {
    val context=LocalContext.current
    if(s.batchStage!=null)return PropagationText(context.resources).stage(
        PropagationStage.entries.firstOrNull{it.name==s.batchStage},s.batchType=="Seed")
    return when(s.plantStatus){
        "GivenAway"->stringResource(R.string.plants_status_given_away)
        "Died"->stringResource(R.string.plants_status_died)
        "Sold"->stringResource(R.string.plants_status_sold)
        "Active"-> if(s.livesElsewhere && !s.livesWith.isNullOrBlank())stringResource(R.string.plant_page_lives_with,s.livesWith.orEmpty())
                    else stringResource(R.string.plants_status_potted_with_other)
        else->stringResource(R.string.plants_unknown_status)
    }
}
