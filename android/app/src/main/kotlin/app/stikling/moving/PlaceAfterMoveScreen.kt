package app.stikling.moving
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import app.stikling.edits.sheetOwner
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.problems.Body
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.core.moving.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

@Composable
internal fun PlaceAfterMoveScreen(collection: CollectionView, onBack: () -> Unit) =
    PlaceAfterMoveScreen(collection, onBack, onBack)

@Composable
internal fun PlaceAfterMoveScreen(collection:CollectionView, onBack:()->Unit, onRooms:()->Unit){
    TransferHost(collection,"placement","Moving.PlaceTitle",R.string.r7_transfer_layout_rooms,true,onBack){s,w,root->
        var snapshot by remember(s) { mutableStateOf<MoveRead?>(null) }
        var reload by remember { mutableIntStateOf(0) }
        var error by remember { mutableStateOf(false) }
        var stamp by rememberSaveable { mutableStateOf("") }
        var choices by diskDraft(root,s.active.sheetOwner,"{}")
        var busy by remember { mutableStateOf(false) }
        var count by rememberSaveable { mutableIntStateOf(0) }
        val scope=rememberCoroutineScope()
        LaunchedEffect(s,reload,collection.revision){ try { snapshot=withContext(Dispatchers.IO){s.store.withPullLock{s.moveRead()}} }
            catch(e:CancellationException){throw e} catch(_:Exception){error=true} }
        if(error){Notice(w.get("Moving.SaveError",w.get("Retry")));TButton(w.get("Retry")){error=false;reload++}}
        val read=snapshot?:return@TransferHost
        val page=read.page
        if(count>0)Notice(w.count("Moving.DoneMoved",count))
        if (choices == LostDraft || stamp.isNotEmpty() && stamp!=read.stamp) {Notice(w.get(if(choices == LostDraft) "DraftLost" else "Changed"));TButton(w.get("Retry")) { choices="{}";stamp="" };return@TransferHost}
        when(page.placementView){
            PlacementView.AllPlaced -> Panel {
                Body(w.get("Moving.PlaceEmpty")); Muted(w.get("Moving.PlaceEmptyHint"))
            }
            PlacementView.NeedsCurrentRoom -> {
                Panel { Body(w.get("Moving.PlaceNoRooms")); Muted(w.get("Moving.PlaceNoRoomsHint")) }
                TPrimary(w.get("Layout.Rooms"),click=onRooms)
            }
            PlacementView.PickRooms->{
                Muted(w.get("Moving.PlaceHint"))
                fun id(k:MoveSubjectKey)=k.type.name+":"+k.id
                val picks=Json.parseToJsonElement(choices).jsonObject
                val form=AfterMoveForm(page.space,page.waiting.flatMap { it.subjects }.mapNotNull{ sub ->
                    picks[id(sub.key)]?.jsonPrimitive?.content?.let { sub.key to it }
                }.toMap())
                fun update(f:AfterMoveForm){ stamp=read.stamp;choices=buildJsonObject { f.picks.forEach{(k,v)->put(id(k),v)} }.toString() }
                val rooms=page.rooms.map { it.id to it.name }
                page.waiting.forEach{group->
                    Text(w.get("Moving.PlaceFrom",group.name), style=MaterialTheme.typography.titleLarge)
                    Choice(w.get("Moving.MoveAllLabel",group.name),"",listOf("" to w.get("Moving.MoveAll"))+rooms){ dest ->
                        if(dest.isNotEmpty())update(form.pickAll(page,group.id,dest)) }
                    group.subjects.forEach{ sub->
                        Panel {
                            Body(listOfNotNull(sub.name,sub.spot).joinToString(" · "))
                            Choice(w.get("Moving.PlaceOneLabel",sub.name),form.picks[sub.key].orEmpty(),listOf("" to w.get("Moving.PickRoom"))+rooms){
                                update(form.pick(page,sub.key,it.ifBlank{null}))
                            }
                        }
                    }
                }
                TPrimary(if(form.picks.isEmpty())w.get("Moving.PlaceSave") else w.count("Moving.PlaceSaveCount",form.picks.size),form.ready(page,busy)){ if(!busy){busy=true;scope.launch{
                    try{ val n=withContext(Dispatchers.IO){s.commitPlacement(stamp,form)};count=n;stamp="";choices="{}";reload++ }
                    catch(e:CancellationException){throw e} catch(_:Exception){error=true;reload++} finally{busy=false}
                }} }
            }
        }
    }
}
