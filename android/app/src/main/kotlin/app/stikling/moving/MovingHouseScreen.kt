package app.stikling.moving

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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

internal data class MoveRead(val page:MovingHousePage,val stamp:String) {
    val review = page.reviewStamp()
}
/** Per-room hashes of sorted typed identities/places and room names. Notes, timestamps and opaque fields never enter. */
internal fun MovingHousePage.reviewStamp() = buildJsonObject {
    for ((id,scope) in moveScopes.toSortedMap()) {
        val digest=MessageDigest.getInstance("SHA-256")
        fun line(words:List<String>) = JsonArray(words.map { JsonPrimitive(it) }).toString()
        for (row in scope.facts.map(::line).sorted()) { digest.update(row.toByteArray(Charsets.UTF_8)); digest.update(0.toByte()) }
        put(id,buildJsonArray { add(scope.name.orEmpty()); add(digest.digest().joinToString("") { "%02x".format(it) }) })
    }
}
internal fun JsonObject.changedMoveRooms(since:JsonObject):List<String> =
    (keys+since.keys).filter { this[it]!=since[it] }.sorted()


/** A draft holds only explicit answers. A move can change which answers make sense for a room. */
internal fun MoveRoom.explicitPlan(row: JsonElement?): RoomPlan? {
    val fields = row as? JsonObject ?: return null
    val move = choices.find { it.name == (fields["move"] as? JsonPrimitive)?.content } ?: return null
    return RoomPlan(id, move, (fields["name"] as? JsonPrimitive)?.contentOrNull)
}

internal fun retainedMovePlans(rooms: List<MoveRoom>, typed: JsonObject, review: JsonObject, reviewed: Boolean) =
    buildJsonObject {
        val byId = rooms.associateBy { it.id }
        for ((id, row) in typed) {
            if (id == "_review") continue
            val room = byId[id]
            // Keep a vanished room's explicit answer visible until the person acknowledges the change.
            if (room?.explicitPlan(row) != null || (room == null && !reviewed)) put(id, row)
        }
        put("_review", review)
    }

/** Use exactly the records used by the loader, not a second snapshot taken after a pull. */
internal suspend fun TransferSession.moveRead(legacy:Boolean=true):MoveRead {
    if (!legacy) return MoveRead(moving(), "")
    // Compatibility with old saved drafts which kept just the hash of every raw record.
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
    val legacy = !stamp.startsWith('{')
    val snapshot=moveRead(legacy)
    check(if (legacy) stamp.isNotEmpty() && snapshot.stamp==stamp else snapshot.review.toString()==stamp)
    val result=MovingPageWrites.move(context(),role,snapshot.page,form);result.writes to result
}
internal suspend fun TransferSession.commitPlacement(choices: Map<MoveSubjectKey,PlacementChoice>) = write {
    val page = moving()
    val checked = page.stillWaiting(choices)
    // Nothing is written if a selected source or target changed after the last visible refresh.
    check(choices.isNotEmpty() && checked.picks.size == choices.size)
    val result=MovingPageWrites.place(context(),role,page,checked); result.writes to result.count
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
        var saveFailed by rememberSaveable { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        val scope=rememberCoroutineScope()
        var stage by rememberSaveable { mutableIntStateOf(0) }
        // Old bundles had only this opaque digest. Keep their answers even when we must ask for review.
        var stamp by rememberSaveable { mutableStateOf("") }
        var day by rememberSaveable { mutableStateOf("") }
        LaunchedEffect(session,reload,collection.revision) {
            try { state=withContext(Dispatchers.IO){session.store.withPullLock { session.moveRead(legacy=stamp.isNotEmpty()) }};failed=false }
            catch(e:CancellationException){throw e} catch(_:Exception){failed=true}
        }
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
        if(saveFailed) Notice(w.get("Moving.SaveError",w.get("Retry")))
        val read=state ?: run { if (!failed) Notice(w.get("Shared.Loading")); return@TransferHost }
        val page=read.page
        val initial=MovingDayForm.start(page)
        if(changed == LostDraft){
            Notice(w.get("DraftLost"));TPrimary(w.get("Account.ImportStartAgain")){
                changed="{}";day="";stage=0;stamp="";failed=false;saveFailed=false
            };return@TransferHost
        }
        val typed=Json.parseToJsonElement(changed).jsonObject
        val since = typed["_review"] as? JsonObject ?: if (stamp.isEmpty() || stamp==read.stamp) read.review else JsonObject(emptyMap())
        val affected = read.review.changedMoveRooms(since)
        if(page.rooms.isEmpty()){
            if (affected.isNotEmpty()) ChangedMoveRooms(affected,since,read.review,typed,w)
            Panel { Body(w.get("Moving.NoRooms")); Muted(w.get("Moving.NoRoomsHint")) }
            TPrimary(w.get("Layout.Rooms"),click=onRooms)
            return@TransferHost
        }
        fun answer(move:RoomMove,name:String?)=buildJsonObject { put("move",move.name);put("name",name.orEmpty()) }
        fun change(room:String, move:RoomMove,name:String?) {
            changed=JsonObject(typed + ("_review" to since) + (room to answer(move,name))).toString()
            stamp=""
        }
        val dayText=day.ifEmpty { initial.day.toString() }
        val date=runCatching { LocalDate.parse(dayText) }.getOrNull()?.takeIf { it.year in 1..9999 }
        val shown = date ?: page.today
        val diary = remember(w,session.language) { DiaryText(w.res,session.language) }
        val form=initial.copy(day=date?:initial.day,answers=page.rooms.zip(initial.answers) { room, default ->
            room.explicitPlan(typed[room.id]) ?: default
        })
        fun retainPlans(review:JsonObject, reviewed:Boolean=false) {
            changed=retainedMovePlans(page.rooms,typed,review,reviewed).toString()
            stamp=""
        }
        val shownStage = if (stage==2 && affected.isNotEmpty()) 1 else stage
        Muted(w.get("Moving.StepOf",shownStage+1,3))
        when(shownStage){
            0->{
                Panel {
                    Text(w.get("Moving.DayHeading"), style=MaterialTheme.typography.titleLarge)
                    Muted(w.get("Moving.DayHint"))
                    DayField(w.get("Moving.DayLabel"), diary.picked(shown,page.today), shown, page.today, page.today) {
                        day=it.toString()
                        retainPlans(since)
                    }
                }
                if(date==null)Notice(w.get("DraftLost"))
                if(date!=null && date>page.today)Notice(w.get("Moving.DayFuture"))
                TPrimary(w.get("Moving.Next"),!failed && date!=null && date<=page.today){day=dayText;retainPlans(since);stage=1}
                TButton(w.get("Common.Cancel"),click=onRooms)
            }
            1->{Text(w.get("Moving.RoomsHeading"), style=MaterialTheme.typography.titleLarge); Muted(w.get("Moving.RoomsHint"))
                if (affected.isNotEmpty()) ChangedMoveRooms(affected,since,read.review,typed,w)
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
                TPrimary(w.get("Moving.Next"),!failed && date!=null && form.ready(page)){
                    retainPlans(read.review,reviewed=true); saveFailed=false; stage=2
                }
                TButton(w.get("Common.Back")){stage=0}
            }
            else->{Text(w.get("Moving.SummaryHeading"), style=MaterialTheme.typography.titleLarge); Muted(w.get("Moving.SummaryDay",session.date(dayText)))
                form.answers.zip(page.rooms).forEach { (a,r)->
                    Panel { Body(r.name+" · "+w.get("Moving.Summary"+a.move.name,MovingDayForm.summaryTarget(a).orEmpty())) }
                }
                Muted(w.get("Moving.SummaryNotes"))
                TPrimary(w.get("Moving.Save"),!failed && !busy && form.ready(page) && date!=null){if(!busy){busy=true;scope.launch{
                    try { val result=withContext(Dispatchers.IO){session.commitMove(since.toString(),form)}
                        day=form.day.toString();results=intArrayOf(result.newRooms,result.moved,result.toPlace) }
                    catch(e:CancellationException){throw e} catch(_:Exception){saveFailed=true;reload++} finally {busy=false}
                }}}
                TButton(w.get("Common.Back"),!busy){stage--}
            }
        }
    }
}

@Composable
private fun ChangedMoveRooms(ids:List<String>,before:JsonObject,now:JsonObject,plans:JsonObject,words:Words) {
    Notice(stringResource(R.string.moving_review_changed))
    for (id in ids) {
        val old=(before[id] as? JsonArray)?.firstOrNull()?.jsonPrimitive?.content.orEmpty()
        val name=(now[id] as? JsonArray)?.firstOrNull()?.jsonPrimitive?.content
        val label=when {
            id==NO_MOVE_ROOM -> stringResource(R.string.moving_outside_rooms)
            name==null -> stringResource(R.string.moving_review_missing,old)
            else -> listOf(old,name).filter { it.isNotBlank() }.distinct().joinToString(" → ")
        }
        Body(label)
        if (name==null && id!=NO_MOVE_ROOM) {
            // A vanished room no longer has an editable card; still show what the person planned for it.
            val previous=plans[id] as? JsonObject ?: continue
            val move=RoomMove.entries.find { it.name==previous["move"]?.jsonPrimitive?.content } ?: continue
            Muted(words.get("Moving.Summary"+move.name,previous["name"]?.jsonPrimitive?.content.orEmpty()))
        }
    }
}
