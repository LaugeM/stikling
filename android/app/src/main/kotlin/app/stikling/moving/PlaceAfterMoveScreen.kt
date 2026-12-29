package app.stikling.moving
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import app.stikling.edits.sheetOwner
import app.stikling.CollectionView
import app.stikling.core.moving.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

@Composable
internal fun PlaceAfterMoveScreen(collection:CollectionView, onBack:()->Unit){
    TransferHost(collection,"placement","Moving.PlaceTitle",true,onBack){s,w,root->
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
        if(count>0)Notice(w.count("Moving.PlaceSaveCount",count))
        if (stamp.isNotEmpty() && stamp!=read.stamp) {Notice(w.get("Changed"));TButton(w.get("Retry")) { choices="{}";stamp="" };return@TransferHost}
        when(page.placementView){
            PlacementView.AllPlaced->{Text(w.get("Moving.PlaceEmpty"));Text(w.get("Moving.PlaceEmptyHint"))}
            PlacementView.NeedsCurrentRoom->{Text(w.get("Moving.PlaceNoRooms"));Text(w.get("Moving.PlaceNoRoomsHint"));TButton(w.get("Layout.Rooms"),click=onBack)}
            PlacementView.PickRooms->{
                Text(w.get("Moving.PlaceHint"))
                fun id(k:MoveSubjectKey)=k.type.name+":"+k.id
                val picks=Json.parseToJsonElement(choices).jsonObject
                val form=AfterMoveForm(page.space,page.waiting.flatMap { it.subjects }.mapNotNull{ sub ->
                    picks[id(sub.key)]?.jsonPrimitive?.content?.let { sub.key to it }
                }.toMap())
                fun update(f:AfterMoveForm){ stamp=read.stamp;choices=buildJsonObject { f.picks.forEach{(k,v)->put(id(k),v)} }.toString() }
                val rooms=page.rooms.map { it.id to it.name }
                page.waiting.forEach{group->
                    Text(w.get("Moving.PlaceFrom",group.name))
                    Choice(w.get("Moving.MoveAllLabel",group.name),"",listOf("" to w.get("Moving.MoveAll"))+rooms){ dest ->
                        if(dest.isNotEmpty())update(form.pickAll(page,group.id,dest)) }
                    group.subjects.forEach{ sub->
                        Text(listOfNotNull(sub.name,sub.spot).joinToString(" · "))
                        Choice(w.get("Moving.PlaceOneLabel",sub.name),form.picks[sub.key].orEmpty(),listOf("" to w.get("Moving.PickRoom"))+rooms){
                            update(form.pick(page,sub.key,it.ifBlank{null}))
                        }
                    }
                }
                TButton(w.get("Moving.PlaceSave"),form.ready(page,busy)){ if(!busy){busy=true;scope.launch{
                    try{ val n=withContext(Dispatchers.IO){s.commitPlacement(stamp,form)};count=n;stamp="";choices="{}";reload++ }
                    catch(e:CancellationException){throw e} catch(_:Exception){error=true;reload++} finally{busy=false}
                }} }
            }
        }
    }
}
