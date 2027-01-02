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
import app.stikling.core.care.SubjectType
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
        LaunchedEffect(s,reload,collection.revision){ try { snapshot=withContext(Dispatchers.IO){s.store.withPullLock{s.moveRead(legacy=stamp.isNotEmpty())}} }
            catch(e:CancellationException){throw e} catch(_:Exception){error=true} }
        if(error){Notice(w.get("Moving.SaveError",w.get("Retry")));TButton(w.get("Retry")){error=false;reload++}}
        val read=snapshot ?: run { if (!error) Notice(w.get("Shared.Loading")); return@TransferHost }
        val page=read.page
        if(count>0)Notice(w.count("Moving.DoneMoved",count))
        // Older app versions saved only a destination. Adopt it only if its complete opening
        // snapshot still matches. Every new pick keeps its own source room and spot instead.
        val readText = choices
        val checked = remember(readText, read, stamp) { runCatching { read.placementChoices(readText,stamp) }.getOrNull() }
        if (checked == null) {
            Notice(w.get(if (choices == LostDraft) "DraftLost" else "Changed"))
            TButton(w.get("Retry")) { choices="{}";stamp="" }
            return@TransferHost
        }
        val form = page.stillWaiting(checked)
        val kept = form.reviewed(page)
        LaunchedEffect(readText,read) {
            if (choices != readText) return@LaunchedEffect // the user has entered a newer choice
            // Removed choices never reappear if the subject comes back on a later pull.
            val safe = placementText(kept)
            if (choices != safe) choices = safe
            stamp = ""
        }
        when(page.placementView){
            PlacementView.AllPlaced -> {
                Panel { Body(w.get("Moving.PlaceEmpty")); Muted(w.get("Moving.PlaceEmptyHint")) }
                TPrimary(w.get("Layout.Rooms"),click=onRooms)
            }
            PlacementView.NeedsCurrentRoom -> {
                Panel { Body(w.get("Moving.PlaceNoRooms")); Muted(w.get("Moving.PlaceNoRoomsHint")) }
                TPrimary(w.get("Layout.Rooms"),click=onRooms)
            }
            PlacementView.PickRooms->{
                Muted(w.get("Moving.PlaceHint"))
                fun update(f:AfterMoveForm){ if (!busy) { stamp="";choices=placementText(f.reviewed(page)) } }
                val rooms=page.rooms.map { it.id to it.name }
                page.waiting.forEach{group->
                    Text(w.get("Moving.PlaceFrom",group.name), style=MaterialTheme.typography.titleLarge)
                    Choice(w.get("Moving.MoveAllLabel",group.name),"",listOf("" to w.get("Moving.MoveAll"))+rooms){ dest ->
                        if(dest.isNotEmpty())update(form.pickAll(page,group.id,dest)) }
                    group.subjects.forEach{ sub->
                        Panel {
                            Body(sub.name)
                            val kind = w.get("Moving.KindPropagation").takeIf { sub.key.type == SubjectType.Propagation }
                            val meta = listOfNotNull(kind,sub.spot).joinToString(" · ")
                            if (meta.isNotEmpty()) Muted(meta)
                            Choice(w.get("Moving.PlaceOneLabel",sub.name),form.picks[sub.key].orEmpty(),listOf("" to w.get("Moving.PickRoom"))+rooms){
                                update(form.pick(page,sub.key,it.ifBlank{null}))
                            }
                        }
                    }
                }
                TPrimary(if(form.picks.isEmpty())w.get("Moving.PlaceSave") else w.count("Moving.PlaceSaveCount",form.picks.size),form.ready(page,busy)){ if(!busy){busy=true;scope.launch{
                    try{ val n=withContext(Dispatchers.IO){s.commitPlacement(kept)};count=n;stamp="";choices="{}";reload++ }
                    catch(e:CancellationException){throw e} catch(_:Exception){error=true;reload++} finally{busy=false}
                }} }
            }
        }
    }
}

private fun placementText(choices: Map<MoveSubjectKey,PlacementChoice>) = buildJsonObject {
    choices.forEach { (key, pick) ->
        put(key.type.name+":"+key.id, buildJsonArray { add(pick.fromRoom); add(pick.fromPlace); add(pick.toRoom) })
    }
}.toString()

private fun MoveRead.placementChoices(text: String, oldStamp: String): Map<MoveSubjectKey,PlacementChoice> {
    val items = Json.parseToJsonElement(text).jsonObject
    val current = mutableMapOf<MoveSubjectKey,PlacementChoice>()
    val legacy = mutableMapOf<MoveSubjectKey,String>()
    for ((id,value) in items) {
        val key = MoveSubjectKey(SubjectType.valueOf(id.substringBefore(':')),id.substringAfter(':'))
        if (value is JsonArray) {
            require(value.size == 3)
            current[key] = PlacementChoice(value[0].jsonPrimitive.content,value[1].jsonPrimitive.content,value[2].jsonPrimitive.content)
        } else {
            require(oldStamp.isNotEmpty() && stamp == oldStamp)
            legacy[key] = value.jsonPrimitive.content
        }
    }
    return current + AfterMoveForm(page.space, legacy).reviewed(page)
}
