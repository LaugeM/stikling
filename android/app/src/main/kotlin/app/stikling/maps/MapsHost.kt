package app.stikling.maps

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.*
import app.stikling.R
import app.stikling.core.edits.*
import app.stikling.core.rooms.*
import app.stikling.core.storage.*
import app.stikling.core.today.*
import app.stikling.edits.*
import app.stikling.plantform.GuardForm
import app.stikling.problems.BackButton
import app.stikling.problems.Buttons
import app.stikling.problems.Heading
import app.stikling.problems.Page
import app.stikling.problems.PrimaryButton
import app.stikling.problems.QuietButton
import app.stikling.problems.SecondaryButton
import app.stikling.storage.saveWrites
import app.stikling.core.settings.personalUnits
import java.util.UUID
import kotlin.time.Clock
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** The host opens these destinations in its existing stack. No changes to the shared menu. */
internal sealed interface MapLink {
    data class Home(val room:String?=null,val plant:String?=null,val cutting:String?=null):MapLink
    data object ArrangeHome:MapLink
    data class Room(val room:String,val subject:String?=null):MapLink
    data class Arrange(val room:String,val spot:String?=null):MapLink
    data class Place(val id:String?):MapLink
    data class Subject(val id:String,val cutting:Boolean):MapLink
    data class Round(val id:String,val start:String?):MapLink
    data class Case(val id:String):MapLink
}

/** When the same screen can open from different stacks, its host supplies the actual
 * previous screen's localized name (including More for a direct menu entry). */
internal val LocalMapParentLabel = compositionLocalOf<String?> { null }

@Composable
internal fun MapBack(defaultLabel: String, enabled: Boolean = true, go: () -> Unit) {
    val label = LocalMapParentLabel.current ?: defaultLabel
    if (enabled) {
        BackButton(label, go)
    } else {
        // The shared button has no enabled argument. Keep the old saving guard for
        // touch, keyboard and accessibility without changing the shared component.
        Box(Modifier.alpha(.38f).clearAndSetSemantics {
            contentDescription = label
            role = Role.Button
            disabled()
        }) { BackButton(label) {} }
    }
}

@Composable
internal fun MapPage(content: @Composable ColumnScope.() -> Unit) = Page(content = content)

@Composable internal fun MapHeading(title: String) = Heading(title)
@Composable internal fun Notice(title: String) = Text(title, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
@Composable internal fun Action(title: String, enabled: Boolean = true, go: () -> Unit) =
    SecondaryButton(title, enabled, go)
@Composable internal fun OpenMaps(active:ActiveRecords,path:String,revision:Long,edit:Boolean,back:()->Unit,unloadedParent:String,body:@Composable (MapsSession,MapBook)->Unit)=
    RecordsPage(active) { key(active.space.id,active.personId,active.role,path) {
        val app=LocalContext.current.applicationContext as StiklingApplication
        val language=stringResource(R.string.today_language)
        var retry by remember{mutableIntStateOf(0)}
        var session by remember(active,language){mutableStateOf<MapsSession?>(null)}
        var book by remember(active,language){mutableStateOf<MapBook?>(null)}
        var error by remember(active,language){mutableStateOf(false)}
        if(!edit || active.canEdit){
            LaunchedEffect(active,language,if(edit)0L else revision,retry) {
                try {
                    val store=app.records.open()
                    val feet=withContext(Dispatchers.IO){store.personalUnits(active.person,TimeZone.currentSystemDefault()).inches}
                    val zone=TimeZone.currentSystemDefault()
                    val dates=withContext(Dispatchers.IO){store.mapDateOrder(active,zone)}
                    val s=MapsSession(store,active,language,{app.sync.state.value.active==active},{app.sync.localWrite(active)},feet,zone,dateOrder=dates)
                    val next=withContext(Dispatchers.IO){s.book()}
                    session=s;book=next;error=false
                }catch(e:CancellationException){throw e}catch(_:Exception){error=true}
            }
        }
        val s=session;val b=book
        if(s!=null&&b!=null&&!error&&(!edit||active.canEdit)) body(s,b) else MapPage {
            MapBack(unloadedParent,go=back)
            when{edit&&!active.canEdit->Notice(stringResource(R.string.map_not_editor))
                error->{Notice(stringResource(R.string.problems_app_read_failed));Action(stringResource(R.string.rooms_try_again)){retry++}}
                else->CircularProgressIndicator()}
        }
    } }

internal class MapSaveModel:ViewModel() {
    var busy by mutableStateOf(false);private set
    var error by mutableStateOf(false); private set
    var gone by mutableStateOf(false);private set
    var completed by mutableIntStateOf(0);private set
    var subject by mutableStateOf<String?>(null);private set
    val question=FormQuestion()
    private val picked=mutableMapOf<String,EditAnswers>()
    fun save(s:MapsSession,form:MapForm){
        if(busy||completed!=0)return
        val who=subject; if(who!=null)picked[who]=question.answers
        busy=true;error=false;gone=false
        viewModelScope.launch{
            try{withContext(Dispatchers.IO){s.save(form,picked.toMap())};completed++}
            catch(e:CancellationException){throw e}
            catch(q:MapQuestion){subject=q.id;question.opened(q.id);question.ask(q.question)}
            catch(_:RoomMapChanged){gone=true}
            catch(_:Exception){error=true}
            finally{busy=false}
        }
    }
}

/** Holds large original/draft copies off the Bundle; saving is independent of the Composition's lifecycle. */
@Composable
internal fun MapEditor(
    session:MapsSession,book:MapBook,room:String?,back:()->Unit,invalidInput:Boolean=false,
    content:@Composable ColumnScope.(MapForm,Boolean,(MapForm)->Unit,((()->Unit))->Unit)->Unit,
){
    val active=session.active
    val root=LocalContext.current.noBackupFilesDir
    val token=rememberSaveable(active.space.id,room){UUID.randomUUID().toString()}
    val copy=remember(active.person,token){SheetCopy(SheetCopy.folder(root,active.person),token)}
    val saver=remember(copy){Saver<String,String>(save={copy.saveText("draft",it)},restore={copy.readText("draft",it)})}
    var text by rememberSaveable(active.space.id,room,stateSaver=saver){mutableStateOf(Json.encodeToString(if(room==null) MapForm.home(book) else MapForm.room(book,book.rooms.first{it.id==room})))}
    val form=remember(text,book){Json.decodeFromString<MapForm>(text).withBook(book)}
    val write=viewModel<MapSaveModel>(key="map|${active.space.id}|${active.person.id}|$room|$token")
    var ask by rememberSaveable(active.space.id,room){mutableStateOf(false)}
    // A changed target must be selected by the caller again after a process restoration.
    var after by remember { mutableStateOf<(() -> Unit)?>(null) }
    var leaveAfter by remember { mutableStateOf<(() -> Unit)?>(null) }
    val canChange=!write.busy&&!write.gone&&write.completed==0
    fun leave(){if(write.busy)return; if(form.dirty||invalidInput){leaveAfter=back;ask=true}else back()}
    BackHandler{leave()}
    GuardForm("maps|$room|$token",active.space.id,null,form.dirty||invalidInput||write.busy,false,leave=back,saving=write.busy)
    val latestBack by rememberUpdatedState(back)
    LaunchedEffect(write.completed){if(write.completed>0)(after?:latestBack).invoke()}
    if (ask) {
        Dialog(onDismissRequest = { ask = false }) {
            Surface(shape = MaterialTheme.shapes.extraLarge) {
                // In short landscape at large text the title and all three choices
                // must scroll together; none of them is a fixed-height footer.
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Heading(stringResource(R.string.map_home_unsaved))
                    PrimaryButton(stringResource(R.string.map_home_save_and_go), !write.busy && !invalidInput, {
                        ask = false
                        after = leaveAfter
                        write.save(session, form)
                    })
                    Action(stringResource(R.string.map_home_go_without_saving)) {
                        ask = false
                        (leaveAfter ?: back).invoke()
                    }
                    QuietButton(stringResource(R.string.rooms_cancel), true, { ask = false })
                }
            }
        }
    }
    MapPage {
        val parent = if (room == null) stringResource(R.string.map_home_title)
            else book.place(room)?.let { stringResource(R.string.map_title, it.name) } ?: stringResource(R.string.map_room_list)
        MapBack(parent, !write.busy) { leave() }
        if(form.missingEdited(book))Notice(stringResource(R.string.map_place_disappeared))
        content(form,canChange,{ if(!write.busy&&write.completed==0)text=Json.encodeToString(it) },{ go->
            if(!write.busy){if(form.dirty||invalidInput){leaveAfter=go;ask=true}else go()}
        })
        if(write.question.question!=null){
            val who=book.place(write.subject.orEmpty())?.name.orEmpty();val label=stringResource(R.string.map_changed)
            val res=LocalContext.current.resources
            val words=remember(who,label,res,session.feet,session.language){MapConflictWords(res,who,session.feet,session.language,label)}
            Notice(label)
            NewerVersion(write.question,words,canChange,{write.save(session,form)},back)
        }
        if(write.gone) Notice(stringResource(R.string.map_map_changed))
        if(write.error) Notice(stringResource(R.string.problems_app_save_failed))
        Buttons {
            PrimaryButton(stringResource(R.string.rooms_save), canChange && !invalidInput, { write.save(session, form) })
            Action(stringResource(R.string.rooms_cancel), !write.busy) { leave() }
        }
    }
}
