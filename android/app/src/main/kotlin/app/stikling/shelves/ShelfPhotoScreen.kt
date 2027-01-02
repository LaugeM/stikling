package app.stikling.shelves

import app.stikling.core.care.SubjectType

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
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
import app.stikling.problems.Body
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import java.util.UUID
import kotlin.math.roundToInt

@Composable internal fun ShelfImage(s:RoomsSession,pic:ShelfPicture,label:String,size:PhotoSize,revision:Long){
    val app=LocalContext.current.applicationContext as StiklingApplication
    val cache=rememberPhotoCache()
    val image by key(s.space,pic.id,size) { produceState<ImageBitmap?>(null,revision){
        val max=if(size==PhotoSize.Full)1600 else 448
        showShelfImage(size, read = { cache.decodeMedia(app.media,s.space,pic.id,it,max) },
            fetchFull = { s.current() && app.sync.fetchFullPhoto(s.space,pic.id) }, show = { value=it })
    } }
    val shape=Modifier.fillMaxWidth().aspectRatio(pic.aspect.toFloat())
    val picture=image
    if(picture!=null) Image(picture,label,shape,contentScale=ContentScale.Fit)
    else Box(shape,contentAlignment=Alignment.Center){Text(stringResource(R.string.stocktake_no_photo))}
}

/** From a tile, room or plant; the caller handles the resolved web backlink and subject route. */
@Composable
internal fun ShelfPhotoScreen(collection:CollectionView,photoId:String,onBack:(ShelfBack)->Unit,
    openSubject:(ShelfSubject)->Unit,markSubject:String?=null,fromRoom:Boolean=false,marking:Boolean=false,markType:SubjectType?=null,
    openList: ()->Unit = { onBack(ShelfBack.List) }){
    var back by remember(collection.space,photoId,markSubject,markType,fromRoom){mutableStateOf<ShelfBack>(ShelfBack.List)}
    val parent = when (val destination = back) {
        ShelfBack.List -> stringResource(R.string.shelf_photos_list_title)
        is ShelfBack.Room -> destination.name ?: stringResource(R.string.rooms_title)
        is ShelfBack.Subject -> destination.item.name
    }
    RoomsHost(collection,"shelf-photo:"+photoId+":"+markSubject+":"+markType+":"+fromRoom,{onBack(back)},parent){s,a,lang->
        var unavailable by rememberSaveable(photoId) { mutableStateOf(false) }
        // Also when the phone was turned while the photo was being deleted
        LaunchedEffect(a.finished) {
            val done=a.finished ?: return@LaunchedEffect
            a.taken()
            if(done.form=="delete|"+photoId) openList()
            if(done.form=="unavailable|"+photoId) unavailable=true
        }
        if(unavailable) Text(stringResource(R.string.shelf_choice_changed), Modifier.live())
        Snapshot(s,collection.revision,a.refresh,lang,{s.shelfView(lang)}){pages->
            val (model,dates)=pages ?: return@Snapshot
            val page=model.detail(photoId,markSubject,fromRoom,marking,markType)
            if(page==null){
                SideEffect { back=ShelfBack.List }
                Text(stringResource(R.string.shelf_photos_gone))
                PrimaryButton(stringResource(R.string.shelf_return_to_list),true,openList)
                return@Snapshot
            }
            SideEffect {back=page.back}
            val title=page.placeName ?: stringResource(R.string.shelf_photos_place_removed)
            Title(title);Muted(dates.day(page.photo.day))
            var markingRequested by rememberSaveable {mutableStateOf(page.startMarking)}
            val markMode = markingRequested && page.mayMark
            var names by rememberSaveable {mutableStateOf(false)}
            var selected by rememberSaveable(page.openMarkId) {mutableStateOf(page.openMarkId)}
            var x by rememberSaveable {mutableDoubleStateOf(.5)};var y by rememberSaveable {mutableDoubleStateOf(.5)}
            var picking by rememberSaveable {mutableStateOf(false)};var markId by rememberSaveable {mutableStateOf("")}
            var search by rememberSaveable {mutableStateOf("")};var deletion by rememberSaveable {mutableStateOf(false)}
            LaunchedEffect(markId,page.dots,picking) {
                if(picking && page.dots.any {it.id==markId}) {selected=markId;picking=false}
            }
            // Back closes the list of plants before it leaves the photo
            fun goBack() {
                when { picking -> picking=false; selected!=null -> selected=null; else -> markingRequested=false }
            }
            RoomBackWhile(picking && markMode && page.mayEdit) { if (!a.busy) picking=false }
            LaunchedEffect(unavailable) { if (unavailable) { picking=false; selected=null } }
            fun pick(p:ShelfPoint){if(!page.mayEdit||!markMode||a.busy)return;x=p.x;y=p.y;unavailable=false;picking=true;search="";markId=UUID.randomUUID().toString()}
            val label=stringResource(R.string.shelf_photos_photo_alt,title)
            val accessible=stringResource(R.string.shelf_photos_mark_keys_label)
            // A panoramic image can be shallower than a wrapped name at 200% text.
            // Keep its marker on the photo; show the whole name immediately underneath instead.
            val belowPhoto = remember(photoId) { mutableStateMapOf<String, Boolean>() }
            // The whole detail handles Escape, including the picker text field and its choices.
            Column(Modifier.fillMaxWidth().onPreviewKeyEvent { e ->
                if (!a.busy && e.type==KeyEventType.KeyDown && e.key==Key.Escape && (picking || selected!=null || markMode)) {
                    goBack(); true
                } else false
            }, verticalArrangement=Arrangement.spacedBy(8.dp)) {
                BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(page.photo.aspect.toFloat()).clipToBounds()
                    .pointerInput(markMode,page.mayEdit){detectTapGestures{pt->if(!markMode)selected=null else ShelfPoint.fromTap(pt.x.toDouble(),pt.y.toDouble(),
                        0.0,0.0,size.width.toDouble(),size.height.toDouble())?.let(::pick)}}) {
                    ShelfImage(s,page.photo,label,PhotoSize.Full,collection.revision)
                    // This focus target has no descendants. Dot buttons are siblings, so Enter/Space
                    // on a focused dot reaches that button, not the crosshair.
                    if (markMode && !picking) Box(Modifier.matchParentSize().onKeyEvent { e ->
                        if (a.busy || e.type!=KeyEventType.KeyDown) false else {
                            val arrow=when(e.key){Key.DirectionLeft->ShelfArrow.Left;Key.DirectionRight->ShelfArrow.Right;Key.DirectionUp->ShelfArrow.Up;Key.DirectionDown->ShelfArrow.Down;else->null}
                            when {arrow!=null->{val p=ShelfPoint(x,y).moved(arrow,e.isShiftPressed);x=p.x;y=p.y;true}
                                e.key==Key.Enter || e.key==Key.Spacebar->{pick(ShelfPoint(x,y));true}
                                else->false}
                        }
                    }.focusable().semantics {contentDescription=accessible})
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
                        val showName = names || selected == dot.id
                        val toggleDot = { selected=if(selected==dot.id)null else dot.id }
                        RoomTextButton(onClick=toggleDot, enabled=!a.busy,
                            modifier=Modifier.align(PhotoLabelAt(dot.point)).widthIn(min=48.dp)
                                .onPreviewKeyEvent { event ->
                                    if (!a.busy && (event.key==Key.Enter || event.key==Key.Spacebar)) {
                                        if (event.type==KeyEventType.KeyUp) toggleDot()
                                        true
                                    } else false
                                }.semantics{contentDescription=nm}){
                            // A name needs a ground of its own to be read over any picture
                            val pill = if(showName) Modifier.background(MaterialTheme.colorScheme.surface,RoundedCornerShape(12.dp))
                                .padding(horizontal=8.dp,vertical=4.dp) else Modifier
                            Text(
                                if(showName) nm else "", style=MaterialTheme.typography.labelLarge,
                                color=MaterialTheme.colorScheme.onSurface,
                                modifier=Modifier.drawWithContent { if(belowPhoto[dot.id] != true) drawContent() }.then(pill),
                                onTextLayout={ layout ->
                                    val clipped = layout.didOverflowHeight || (0 until layout.lineCount).any { line ->
                                        layout.isLineEllipsized(line) || layout.getLineRight(line)-layout.getLineLeft(line)>layout.size.width+1
                                    }
                                    if (showName && clipped) belowPhoto[dot.id] = true
                                    else belowPhoto.remove(dot.id)
                                },
                            )
                        }
                    }
                    if(markMode)Text("+",Modifier.offset {IntOffset((w*x).roundToInt().coerceIn(0,w),(h*y).roundToInt().coerceIn(0,h))})
                }
                page.dots.forEach { dot ->
                    if ((names || selected == dot.id) && belowPhoto[dot.id] == true) {
                        // The marker still announces the name; don't make TalkBack read the same name twice.
                        Body(dot.subject.name, Modifier.clearAndSetSemantics { })
                    }
                }
                val namesLabel = stringResource(R.string.shelf_photos_show_names)
                val namesState = Modifier.semantics{toggleableState=androidx.compose.ui.state.ToggleableState(names)}
                if (page.mayEdit) RoomTextButton(onClick={names=!names}, modifier=namesState){ Text(namesLabel) }
                else PrimaryButton(namesLabel, true, {names=!names}, namesState)
                val d=page.dots.firstOrNull{it.id==selected}
                if(d!=null){Text(d.subject.name)
                    if(markMode&&page.mayEdit)RoomTextButton(enabled=!a.busy,onClick={a.run(done={selected=null}){s.unmark(photoId,d.id)}}){Text(stringResource(R.string.r7_labelremove))}
                    else RoomTextButton(onClick={openSubject(d.subject)}){Text(stringResource(R.string.r7_labelopen))}
                }
                if(page.mayMark){
                    val markLabel = stringResource(R.string.shelf_photos_mark_plants)
                    val toggle = Modifier.semantics{toggleableState=androidx.compose.ui.state.ToggleableState(markMode)}
                    val toggleMark = { markingRequested=!markMode; picking=false; selected=null }
                    if (!markMode) PrimaryButton(markLabel, !a.busy, toggleMark, toggle)
                    else RoomTextButton(onClick=toggleMark, enabled=!a.busy, modifier=toggle){ Text(stringResource(R.string.shelf_mark_done)) }
                    if(markMode){
                        Muted(stringResource(R.string.shelf_photos_mark_hint))
                        if(!picking){ // Native adjustable controls are usable without pointing at an image.
                            Text("X: "+(x*100).roundToInt()+" %");Slider(x.toFloat(),{if(!a.busy)x=it.toDouble()},enabled=!a.busy,modifier=Modifier.semantics{contentDescription="X"})
                            Text("Y: "+(y*100).roundToInt()+" %");Slider(y.toFloat(),{if(!a.busy)y=it.toDouble()},enabled=!a.busy,modifier=Modifier.semantics{contentDescription="Y"})
                            PrimaryButton(stringResource(R.string.shelf_photos_pick_title), !a.busy, {pick(ShelfPoint(x,y))})
                        } else {
                            Heading(stringResource(R.string.shelf_photos_pick_title))
                            OutlinedTextField(search,{if(!a.busy)search=it},enabled=!a.busy,label={Text(stringResource(R.string.shelf_photos_pick_search))},modifier=Modifier.fillMaxWidth())
                            val choices=model.picks(photoId,search)
                            if(choices.items.isEmpty())Text(stringResource(R.string.shelf_photos_pick_none))
                            choices.items.forEach {subject->RoomTextButton(enabled=!a.busy,onClick={
                                val reserve=markId;val point=ShelfPoint(x,y)
                                var stale=false
                                a.run(done={if (!stale) selected=reserve; picking=false},
                                    result={if (stale) RoomDone("unavailable|"+photoId) else null}){
                                    try { s.mark(reserve,photoId,subject,point) }
                                    catch (_: ShelfChoiceChanged) { stale=true }
                                }
                            }){Text(subject.name)}}
                            if(choices.hasMore)Text(stringResource(R.string.shelf_photos_pick_more,choices.items.size))
                            RoomTextButton(onClick={picking=false},enabled=!a.busy){Text(stringResource(R.string.r7_cancel))}
                        }
                    }
                }
                Heading(stringResource(R.string.shelf_photos_marked_heading))
                if(page.listed.isEmpty()) Panel {
                    Body(stringResource(R.string.shelf_photos_none_marked))
                    Muted(stringResource(R.string.shelf_photos_none_marked_hint))
                }
                page.listed.forEach {dot->
                    Panel {
                        RoomTextButton(onClick={selected=dot.id;openSubject(dot.subject)}){Column {
                            Body(dot.subject.name)
                            if(dot.faded) Muted(fadedLabel(dot.subject))
                        }}
                    }
                }
                if(page.mayEdit)RoomTextButton(onClick={deletion=true},enabled=!a.busy){Text(stringResource(R.string.shelf_photos_delete_photo))}
                if(deletion)AlertDialog(onDismissRequest={deletion=false},text={Text(stringResource(R.string.shelf_photos_delete_confirm))},
                    confirmButton={RoomTextButton(enabled=!a.busy,onClick={
                        a.run(done={deletion=false},result={RoomDone("delete|"+photoId)}){s.removePicture(photoId)}
                    }){Text(stringResource(R.string.r7_remove))}},
                    dismissButton={RoomTextButton(onClick={deletion=false}){Text(stringResource(R.string.r7_cancel))}})
            }
        }
    }
}

/** Clamp the whole measured label, not a nominal 48dp touch target, to the actual photo. */
private data class PhotoLabelAt(val point: ShelfPoint) : Alignment {
    override fun align(size: IntSize, space: IntSize, layoutDirection: LayoutDirection): IntOffset =
        IntOffset(
            (space.width * point.x - size.width / 2.0).roundToInt().coerceIn(0, (space.width - size.width).coerceAtLeast(0)),
            (space.height * point.y - size.height / 2.0).roundToInt().coerceIn(0, (space.height - size.height).coerceAtLeast(0)),
        )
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
