package app.stikling.shelves

import app.stikling.LocalMenuLabel
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.*
import app.stikling.R
import app.stikling.core.care.SubjectType
import app.stikling.core.lights.RoomScreenEdits
import app.stikling.core.shelves.*
import app.stikling.core.today.RecordWrite
import app.stikling.core.sync.PhotoSize
import app.stikling.photos.*
import app.stikling.plantform.GuardForm
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.readings.*
import app.stikling.problems.Body
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import app.stikling.storage.recordsForWrites
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.storage.webField
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.*
import java.util.UUID

/** From More (no filter) or a room/spot; [openPhoto] receives the photo id and mark mode. The list is where back goes. */
@Composable
internal fun ShelfPhotosScreen(collection:CollectionView,onBack:()->Unit,openPhoto:(String,Boolean)->Unit,placeFilter:String?=null,
    /** What the button back says when the screen wasn't opened from More or the place itself. */
    backLabel:Int?=null){
    val origin = stringResource(backLabel ?: if (placeFilter == null) LocalMenuLabel.current else R.string.rooms_title)
    RoomsHost(collection,"shelf-list:"+placeFilter,onBack,origin){s,a,lang->
        var filter by rememberSaveable {mutableStateOf(placeFilter)}
        var adding by rememberSaveable {mutableStateOf(false)}
        // Names the photos that wait for the place. Never blank, since a target for them needs an id.
        var token by rememberSaveable {mutableStateOf(UUID.randomUUID().toString())}
        var place by rememberSaveable {mutableStateOf("")}
        var pickedId by rememberSaveable {mutableStateOf<String?>(null)}
        var presetId by rememberSaveable {mutableStateOf<String?>(null)}
        var submitted by rememberSaveable {mutableStateOf(arrayListOf<String>())}
        var rejected by rememberSaveable {mutableIntStateOf(0)}
        /** What the box for the place started with. */
        var preset by rememberSaveable {mutableStateOf("")}
        var discard by rememberSaveable {mutableStateOf(false)}
        val activity=LocalActivity.current as? MainActivity
        val app=androidx.compose.ui.platform.LocalContext.current.applicationContext as StiklingApplication
        val state by app.photos.state.collectAsStateWithLifecycle()
        val target=remember(s,token){ PhotoTarget(s.space,SubjectType.Place,token,draft=true) }
        val busy=target in state.busy || a.busy
        val mayChange = { !a.busy && target !in app.photos.state.value.busy }
        val files=state.waiting.orEmpty().filter {it.draft==token}
        val unsavedForms=LocalUnsavedForms.current
        // One still being copied, or not read yet after Android stopped the app, goes with the form too
        val hasPhotos=files.isNotEmpty() || target in state.busy || target in state.later ||
            (state.waiting==null && unsavedForms?.hasPhotos(token)==true)
        val dirty=hasPhotos || place!=preset || pickedId!=presetId
        fun leave(){ if(!a.busy){ app.photos.drop(target);adding=false;discard=false;a.forgetError() } }
        // Another tab asks before it drops the draft, and the photos waiting for it
        if(adding && s.active.canEdit) GuardForm(token,s.space.id,makes=SubjectType.Place,
            unsaved=if(dirty || a.busy) true else if(state.waiting!=null) false else null,
            photos=hasPhotos,leave=::leave,saving=a.busy)
        // The save can end after the phone was turned, so the form that is here then opens the photo
        LaunchedEffect(a.finished) {
            val done=a.finished ?: return@LaunchedEffect
            a.taken()
            if(adding && done.form==token){
                // The photo's page can cover this one at once, and a covered form is still asked about
                unsavedForms?.forget(token)
                submitted=arrayListOf();adding=false
                val outcome=ShelfPhotoRules.afterAdd(done.added,done.failed)
                if(outcome is ShelfAddResult.OpenForMarking) openPhoto(outcome.photoId,true)
            }
        }
        Snapshot(s,collection.revision,a.refresh,lang,{s.shelfView(lang)}){result->
            val (model,dates)=result ?:return@Snapshot
            val page=remember(model,filter) { model.list(filter) }
            // Show all clears the list filter, not the room this screen was opened from.
            val parent=model.placeName(placeFilter)
            val title = stringResource(R.string.shelf_photos_list_title)
            RoomParent(if (adding && page.mayEdit) title else parent.takeIf { backLabel == null })
            Title(title)
            if(adding && page.mayEdit){
                Heading(stringResource(R.string.shelf_photos_add_title))
                SideEffect { a.formOpened(token) }
                val currentName=model.placeName(pickedId)
                val placeGone=pickedId!=null && currentName==null
                Panel {
                    OutlinedTextField(currentName ?: place,{if(mayChange()){place=it;pickedId=null}},label={Text(stringResource(R.string.shelf_photos_add_place_label))},
                        modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=!busy)
                    if(placeGone) Text(stringResource(R.string.rooms_gone),Modifier.live())
                    Muted(stringResource(R.string.shelf_photos_add_place_hint))
                    page.rooms.forEach {room->
                        RoomTextButton(onClick={if(mayChange()){place=room.name;pickedId=room.id}},enabled=!busy){Text(room.name)}
                        room.spots.forEach {spot->val text=room.name+" / "+spot.name
                            RoomTextButton(onClick={if(mayChange()){place=text;pickedId=spot.id}},enabled=!busy){Text(text)}}
                    }
                }
                val button=state.button?.takeIf {it.target==target}
                val enabled=!placeGone && ShelfPhotoRules.canAdd(currentName ?: place,busy,s.role)
                // Death after the atomic record write but before the success callback: do not ask for the photo again.
                LaunchedEffect(token,submitted,busy,state.waiting?.size) {
                    if(!busy && files.isEmpty() && state.waiting!=null && submitted.isNotEmpty()){
                        try {
                            val committed=withContext(Dispatchers.IO){s.store.withPullLock {
                                submitted.all {id->s.one("photos",id)?.let{r-> r.isLiveForLinks() &&
                                    (r.data.webField("subjectType") as? JsonPrimitive)?.content?.equals("Place",true)==true}==true}
                            }}
                            if(s.current() && committed && adding && a.finished==null){
                                unsavedForms?.forget(token)
                                val ids=submitted;submitted=arrayListOf();adding=false
                                // The save ended without anyone hearing of it, so the sync hasn't either
                                s.saved()
                                val outcome=ShelfPhotoRules.afterAdd(ids,rejected)
                                if(outcome is ShelfAddResult.OpenForMarking) openPhoto(outcome.photoId,true)
                            }
                        } catch(e:CancellationException){throw e} catch(_:Exception){ /* remain on the form for retry */ }
                    }
                }
                AddPhotoButton(target in state.busy,button,
                    {activity?.photoLaunchers?.takePhoto(target)},{activity?.photoLaunchers?.chooseFromGallery(target)},
                    enabled=enabled&&activity!=null,missing=state.missingFor(target),onMissingSeen=app.photos::missingSeen)
                files.forEach { f->Text(f.photo.fileName ?: f.photo.fileDate.toString()) }
                val close={if(!a.busy){if(dirty)discard=true else leave()}}
                RoomBackWhile(true,close)
                if(discard) LeaveDialog(photos=hasPhotos,stay={discard=false},leave={discard=false;leave()})
                PrimaryButton(stringResource(R.string.r7_save), enabled && files.isNotEmpty(), {
                    val destination=place;val selected=pickedId;var owner="";var added=listOf<String>();var changed=false
                    val failed=button?.problems?.values?.sum() ?: 0
                    submitted=ArrayList(files.map {it.id});rejected=failed
                    val opening=token
                    a.run(result={RoomDone(opening,added,failed)}){
                        app.photos.saveWith(target,s.active,resolvedOwner={owner}) { store,items->
                            require(s.current() && store===s.store && items.isNotEmpty())
                            val ctx=s.context(); val places=RoomScreenEdits.places(s.all("places"),ctx)
                            val dest=ShelfPhotoRules.placeForAdd(destination,places,s.role,ctx,selected)
                            owner=requireNotNull(dest.id)
                            val writes=dest.writes + ShelfPhotoRules.recordPhotos(owner,items,s.all("photos"),s.role,ctx)
                            val records=store.recordsForWrites(writes,::IllegalStateException)
                            require(s.current())
                            added=items.map {it.id};changed=records.isNotEmpty();records
                        }
                        if(changed)s.saved()
                    }
                })
                RoomTextButton(onClick=close,enabled=!a.busy){Text(stringResource(R.string.r7_cancel))}
            } else {
                Muted(stringResource(R.string.shelf_photos_list_intro))
                if(page.filtered)RoomTextButton(onClick={filter=null}){Text(stringResource(R.string.shelf_photos_show_all))}
                if(page.mayEdit) PrimaryButton(stringResource(R.string.shelf_photos_add_photo), true, {
                    token=UUID.randomUUID().toString();submitted=arrayListOf();rejected=0
                    preset=page.preset.orEmpty();place=preset
                    presetId=filter.takeIf { page.preset!=null };pickedId=presetId;adding=true
                })
                if(page.groups.isEmpty()) Text(stringResource(if(page.filtered)R.string.shelf_photos_empty_place else R.string.shelf_photos_empty_all))
                page.groups.forEach { g->
                    Heading(g.name ?: stringResource(R.string.shelf_photos_place_removed))
                    g.tiles.forEach { tile->key(tile.photo.id){
                        val label=stringResource(R.string.shelf_photos_tile_label,dates.day(tile.photo.day))
                        Panel {
                            RoomTextButton(onClick={openPhoto(tile.photo.id,false)}){Column {
                                ShelfImage(s,tile.photo,label,PhotoSize.Thumbnail,collection.revision)
                                Body(label)
                                Muted(if(tile.marks==0) stringResource(R.string.shelf_photos_tile_none_marked)
                                    else pluralStringResource(R.plurals.shelf_photos_tile_marked,tile.marks,tile.marks))
                            }}
                        }
                    }}
                }
            }
        }
    }
}
