package app.stikling.moving

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import app.stikling.edits.sheetOwner
import app.stikling.CollectionView
import app.stikling.plants.DayField
import app.stikling.plants.DiaryText
import app.stikling.R
import app.stikling.problems.Body
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import androidx.compose.ui.semantics.clearAndSetSemantics
import app.stikling.core.moving.*
import app.stikling.core.storage.*
import kotlinx.coroutines.*
import kotlinx.datetime.LocalDate
import java.security.MessageDigest
import kotlinx.serialization.json.*

internal data class MoveRead(val page:MovingHousePage,val stamp:String)

/** Use exactly the records used by the loader, not a second snapshot taken after a pull. */
internal suspend fun TransferSession.moveRead():MoveRead {
    val digest=MessageDigest.getInstance("SHA-256")
    fun field(s:String) { val b=s.toByteArray();digest.update(java.nio.ByteBuffer.allocate(4).putInt(b.size).array());digest.update(b) }
    val page=MovingHousePageLoader { space,kind ->
        store.list(space,kind).also { records ->
            field(kind)
            records.sortedBy { it.key.id }.forEach { field(it.key.id);field(it.json) }
        }
    }.load(context(),role,language)
    return MoveRead(page, digest.digest().joinToString("") { "%02x".format(it) })
}
internal suspend fun TransferSession.commitMove(stamp:String, form:MovingDayForm) = write {
    val snapshot=moveRead();check(snapshot.stamp==stamp)
    val result=MovingPageWrites.move(context(),role,snapshot.page,form);result.writes to result
}
internal suspend fun TransferSession.commitPlacement(stamp:String,form:AfterMoveForm) = write {
    val snapshot=moveRead();check(snapshot.stamp==stamp)
    val result=MovingPageWrites.place(context(),role,snapshot.page,form); result.writes to result.count
}

@Composable
internal fun MovingHouseScreen(collection: CollectionView, onBack: () -> Unit, onPlace: () -> Unit, onCatalogue: () -> Unit) =
    MovingHouseScreen(collection, onBack, onPlace, onCatalogue, onBack)

@Composable
internal fun MovingHouseScreen(collection:CollectionView,onBack:()->Unit,onPlace:()->Unit,onCatalogue:()->Unit, onRooms:()->Unit) {
    TransferHost(collection,"moving","Moving.Title",R.string.r7_transfer_layout_rooms,true,onBack) { session,w,root ->
        var reload by remember { mutableIntStateOf(0) }
        var state by remember(session) { mutableStateOf<MoveRead?>(null) }
        var failed by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        val scope=rememberCoroutineScope()
        LaunchedEffect(session,reload,collection.revision) {
            try { state=withContext(Dispatchers.IO){session.store.withPullLock { session.moveRead() }};failed=false }
            catch(e:CancellationException){throw e} catch(_:Exception){failed=true}
        }
        var stage by rememberSaveable { mutableIntStateOf(0) }
        var stamp by rememberSaveable { mutableStateOf("") }
        var day by rememberSaveable { mutableStateOf("") }
        var changed by diskDraft(root,session.active.sheetOwner,"{}")
        var results by rememberSaveable { mutableStateOf(intArrayOf()) }
        // The short visual lead restates information already spoken in the steps below.
        Muted(w.get("Moving.RowDetail"), Modifier.clearAndSetSemantics { })
        // The web's link stands in the head of the page, also when there is nothing left to place or the move is done.
        TButton(w.get("Moving.LinkFromMoving"),click=onCatalogue)
        if(results.isNotEmpty()){
            Panel {
                Text(w.get("Moving.DoneHeading"), style = MaterialTheme.typography.titleLarge)
                Muted(w.get("Moving.DoneText",session.date(day)))
                listOf("DoneNewRooms","DoneMoved","DoneToPlace").forEachIndexed { i,k ->
                    if(results[i]>0) Body(w.count("Moving."+k,results[i]))
                }
            }
            if (results[2] > 0) {
                TPrimary(w.get("Moving.DonePlace"), click=onPlace)
                TButton(w.get("Moving.DoneBack"), click=onRooms)
            } else TPrimary(w.get("Moving.DoneBack"), click=onRooms)
            return@TransferHost
        }
        if(failed){Notice(w.get("Moving.SaveError",w.get("Retry")));TButton(w.get("Retry")){reload++}}
        val read=state ?: return@TransferHost
        val page=read.page
        val initial=MovingDayForm.start(page)
        if(changed == LostDraft || stamp.isNotEmpty() && stamp!=read.stamp){
            Notice(w.get(if (changed == LostDraft) "DraftLost" else "Changed"));TPrimary(w.get("Account.ImportStartAgain")){
                changed="{}";day="";stage=0;stamp=read.stamp;failed=false
            };return@TransferHost
        }
        if(page.rooms.isEmpty()){
            Panel { Body(w.get("Moving.NoRooms")); Muted(w.get("Moving.NoRoomsHint")) }
            return@TransferHost
        }
        val typed=Json.parseToJsonElement(changed).jsonObject
        fun change(room:String, move:RoomMove,name:String?) {
            stamp=read.stamp
            changed=JsonObject(typed + (room to buildJsonObject { put("move",move.name);put("name",name.orEmpty()) })).toString()
        }
        val dayText=day.ifEmpty { initial.day.toString() }
        val date=runCatching { LocalDate.parse(dayText) }.getOrNull()?.takeIf { it.year in 1..9999 }
        val shown = date ?: page.today
        val diary = remember(w,session.language) { DiaryText(w.res,session.language) }
        val form=initial.copy(day=date?:initial.day,answers=initial.answers.map { answer ->
            typed[answer.roomId]?.jsonObject?.let { row -> RoomPlan(answer.roomId,RoomMove.valueOf(row.getValue("move").jsonPrimitive.content),row.getValue("name").jsonPrimitive.content) } ?: answer
        })
        Muted(w.get("Moving.StepOf",stage+1,3))
        when(stage){
            0->{
                Panel {
                    Text(w.get("Moving.DayHeading"), style=MaterialTheme.typography.titleLarge)
                    Muted(w.get("Moving.DayHint"))
                    DayField(w.get("Moving.DayLabel"), diary.picked(shown,page.today), shown, page.today, page.today) {
                        day=it.toString()
                        stamp=read.stamp
                    }
                }
                if(date==null)Notice(w.get("DraftLost"))
                if(date!=null && date>page.today)Notice(w.get("Moving.DayFuture"))
                TPrimary(w.get("Moving.Next"),date!=null && date<=page.today){day=dayText;stamp=read.stamp;stage++}
            }
            1->{Text(w.get("Moving.RoomsHeading"), style=MaterialTheme.typography.titleLarge); Muted(w.get("Moving.RoomsHint"))
                page.rooms.zip(form.answers).forEach { (r,a)->
                    Panel {
                        Text(r.name,style=MaterialTheme.typography.titleMedium)
                        Muted(w.count("Common.Plant",r.plants)+" · "+w.count("Tidy.ImportPropagation",r.propagations))
                        Choice(w.get("Moving.WhatHappensTo",r.name),a.move.name,r.choices.map { it.name to w.get("Moving."+it.name) }) {
                            change(r.id,RoomMove.valueOf(it),a.newRoom)
                        }
                        Muted(w.get("Moving."+a.move.name+"Hint"))
                        if(a.move==RoomMove.GoesTo){
                            OutlinedTextField(a.newRoom.orEmpty(),{change(r.id,a.move,it)},Modifier.fillMaxWidth(),label={Text(w.get("Moving.NewRoomLabel"))})
                            form.namesMade(r.id,session.language).forEach { n->TButton(n){change(r.id,a.move,n)} }
                        }
                    }
                }
                if(!form.named())Notice(w.get("Moving.NeedsName"))
                TPrimary(w.get("Moving.Next"),form.named()){stage++}
                TButton(w.get("Common.Back")){stage--}
            }
            else->{Text(w.get("Moving.SummaryHeading"), style=MaterialTheme.typography.titleLarge); Muted(w.get("Moving.SummaryDay",session.date(dayText)))
                form.answers.zip(page.rooms).forEach { (a,r)->
                    Panel { Body(r.name+" · "+w.get("Moving.Summary"+a.move.name,MovingDayForm.summaryTarget(a).orEmpty())) }
                }
                Muted(w.get("Moving.SummaryNotes"))
                TPrimary(w.get("Moving.Save"),!busy && form.ready(page) && date!=null){if(!busy){busy=true;scope.launch{
                    try { val result=withContext(Dispatchers.IO){session.commitMove(stamp,form)}
                        day=form.day.toString();results=intArrayOf(result.newRooms,result.moved,result.toPlace) }
                    catch(e:CancellationException){throw e} catch(_:Exception){failed=true;reload++} finally {busy=false}
                }}}
                TButton(w.get("Common.Back"),!busy){stage--}
            }
        }
    }
}
