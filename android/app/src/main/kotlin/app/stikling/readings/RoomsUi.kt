package app.stikling.readings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.*
import app.stikling.R
import app.stikling.core.edits.*
import app.stikling.core.lights.RoomReadingProblem
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.edits.*
import app.stikling.plantform.GuardForm
import app.stikling.problems.BackButton
import app.stikling.problems.Page
import app.stikling.problems.PrimaryButton
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.util.UUID

/** Scope is cancelled when switching sign-in, collection, role or route. Check the same identity again at commit. */
@Composable
internal fun RoomsHost(collection:CollectionView,route:String,back:()->Unit,defaultParent:String,
    waitForSnapshot:Boolean=false, openStore:(suspend ()->RecordStore)?=null,
    content:@Composable (RoomsSession, ScreenActions, String)->Unit) {
    val app=LocalContext.current.applicationContext as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val active=sync.active?.takeIf { it.space==collection.space }
    val language=stringResource(R.string.today_language)
    key(route,active?.sheetOwner,active?.role?.name,active?.canEdit) {
        // A restored reading draft lives below two loads. Neither placeholder owns its saved position.
        val snapshotReady=remember(active,language) { mutableStateOf(false) }
        Page(Modifier, ready=!waitForSnapshot || snapshotReady.value) {
            var formBack by remember { mutableStateOf<(() -> Unit)?>(null) }
            val parent = remember { mutableStateOf<String?>(null) }
            CompositionLocalProvider(RoomBack provides { f -> formBack=f }, RoomParentName provides parent,
                RoomScrollReady provides if(waitForSnapshot) snapshotReady else null) {
                BackButton(parent.value ?: defaultParent, onClick = { formBack?.invoke() ?: back() })
                if(active!=null) {
                    var session by remember(active) { mutableStateOf<RoomsSession?>(null) }
                    var failed by remember(active) { mutableStateOf(false) }
                    var retry by remember(active) { mutableIntStateOf(0) }
                    LaunchedEffect(active,retry) {
                        failed=false
                        try {
                            if (app.sync.state.value.active!=active || !app.sync.isSignedIn(active)) return@LaunchedEffect
                            val store=withContext(Dispatchers.IO) { openStore?.invoke() ?: app.records.open() }
                            if (app.sync.state.value.active==active && app.sync.isSignedIn(active)) session=RoomsSession(store,active,
                                { app.sync.state.value.active==active && app.sync.isSignedIn(active) },{ app.sync.localWrite(active) })
                        } catch(e:CancellationException){throw e} catch(_:Exception){ failed=true }
                    }
                    val s=session
                    if(s!=null) {
                        // It outlives turning the phone, so a save under way ends and an open question stays
                        val a=viewModel<RoomFormModel>(key="room-form|${active.space.id}|${active.sheetOwner}|$route").actions
                        SideEffect { a.current=s.current }
                        // They also outlive the screen, so one opened anew doesn't start with an old message
                        var opened by rememberSaveable { mutableStateOf(false) }
                        LaunchedEffect(a) { if(!opened) { opened=true;a.forgetError() } }
                        if(a.error) Text(stringResource(R.string.plant_form_not_saved),Modifier.live())
                        content(s,a,language)
                    } else if(failed) RetryRoom { retry++ } else CircularProgressIndicator()
                } else Text(stringResource(R.string.rooms_failed),Modifier.live())
            }
        }
    }
}

private val RoomScrollReady = staticCompositionLocalOf<MutableState<Boolean>?> { null }

// Only the caption changes when a snapshot or a draft resolves the parent.
private val RoomParentName = staticCompositionLocalOf<MutableState<String?>?> { null }
@Composable internal fun RoomParent(label: String?) {
    val parent = RoomParentName.current
    DisposableEffect(parent, label) {
        parent?.value = label
        onDispose { parent?.value = null }
    }
}

/** Text links retain their button semantics; straight edges and padding leave room for wrapped labels. */
@Composable internal fun RoomTextButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    TextButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), enabled = enabled,
        shape = RectangleShape, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), content = content)
}

internal val RoomBack = staticCompositionLocalOf<(((() -> Unit)?) -> Unit)> { {} }
@Composable internal fun RoomBackWhile(active:Boolean,route:()->Unit) {
    val host=RoomBack.current
    val current by rememberUpdatedState(route)
    DisposableEffect(active,host) { if(active) host { current() }; onDispose { if(active) host(null) } }
    BackHandler(enabled=active) { current() }
}
internal fun Modifier.live()=semantics { liveRegion=LiveRegionMode.Polite }
@Composable internal fun RetryRoom(block:()->Unit) {
    Text(stringResource(R.string.rooms_failed),Modifier.live())
    RoomTextButton(onClick=block){ Text(stringResource(R.string.rooms_try_again)) }
}
/** A write that ended well, for whichever screen is there to hear it. */
internal data class RoomDone(val form:String,val added:List<String> = emptyList(),val failed:Int=0)

internal class ScreenActions(private val scope:CoroutineScope,var current:()->Boolean) {
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf(false); private set
    var refresh by mutableIntStateOf(0); private set
    var finished by mutableStateOf<RoomDone?>(null); private set
    /** What the open form asks before it can be saved. */
    val question=FormQuestion()
    /** A form starts without the question and the message of the one before it. */
    fun formOpened(form:String){ if(question.form!=form)error=false; question.opened(form) }
    fun taken(){finished=null}
    /** The message belongs to the form that couldn't be saved, and goes with it. */
    fun forgetError(){ if(!busy)error=false }
    /** [asks] is for a form that shows [question]. [result] is read when [work] has ended well. */
    fun run(asks:Boolean=false,done:()->Unit={},result:()->RoomDone?={null},work:suspend ()->Unit){
        if(busy || !current()) return
        busy=true;error=false
        scope.launch {
            try { withContext(Dispatchers.IO){check(current());work()}; if(current()){refresh++;finished=result();done()} }
            catch(e:CancellationException){throw e}
            catch(e:AskFirst){if(asks) question.ask(e.question) else error=true}
            catch(_:Exception){question.hide();error=true}
            finally{busy=false}
        }
    }
}
internal class RoomFormModel:ViewModel() { val actions=ScreenActions(viewModelScope) { false } }
@Composable internal fun <T> Snapshot(s:RoomsSession, revision:Long, refresh:Int, locale:String,
    read:suspend ()->T?, show:@Composable (T?)->Unit) {
    val scrollReady=RoomScrollReady.current
    var data by remember(s,locale){ mutableStateOf<T?>(null) }
    var filled by remember(s,locale){ mutableStateOf(false) }; var failed by remember(s,locale){ mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(s,locale,revision,refresh,retry) {
        failed=false
        try { val next=withContext(Dispatchers.IO){read()}; if(s.current()){
            data=next;filled=true;scrollReady?.value=true
        } }
        catch(e:CancellationException){throw e} catch(_:Exception){failed=true;scrollReady?.value=false}
    }
    if(failed) RetryRoom {retry++} else if(filled) show(data) else CircularProgressIndicator()
}

internal fun JsonObject.box(field:String)=(this[field] as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun strings(m:Map<String,String>)=JsonObject(m.mapValues {JsonPrimitive(it.value)})
internal class RoomDraft(private val state:MutableState<String>,private val closed:()->Unit={}){
    val open get()=state.value.isNotEmpty()
    val data get()=Json.parseToJsonElement(state.value).jsonObject
    val id get()=data.box("id")
    /** Tells one opening of a form from the next, also of the same record. */
    val form get()=data.box("form")
    /** The name of the room or spot when the form opened. */
    val place get()=data.box("place")
    val existing get()=data["raw"]!=JsonNull
    val values get()=data.getValue("values").jsonObject.mapValues {it.value.jsonPrimitive.content}
    val initial get()=data.getValue("initial").jsonObject
    fun raw(s:RoomsSession,kind:String)=data["raw"]?.jsonPrimitive?.contentOrNull?.let {RawRecord.read(s.space,kind,it)}
    fun start(record:RawRecord?, values:Map<String,String>, units:String="", place:String="") {
        state.value=buildJsonObject {
            put("id",record?.key?.id ?: UUID.randomUUID().toString());put("raw",JsonPrimitive(record?.json))
            put("form",UUID.randomUUID().toString());put("place",place)
            put("units",units);put("values",strings(values));put("initial",strings(values))
        }.toString()
    }
    val dirty get()=open && data["values"]!=data["initial"]
    fun set(field:String,v:String){ state.value=JsonObject(data+("values" to strings(values+(field to v)))).toString() }
    fun close(){state.value="";closed()}
}
/** A long draft goes in a file among the signed-in person's open sheets, which signing out deletes. */
@Composable internal fun rememberRoomDraft(person:RecordSpace):RoomDraft{
    val token=rememberSaveable {UUID.randomUUID().toString()}
    val app=LocalContext.current.applicationContext as StiklingApplication
    val copy=remember(token,person) { SheetCopy(SheetCopy.folder(app.noBackupFilesDir,person),token) }
    val text=rememberSaveable(stateSaver=Saver<String,String>(save={copy.saveText("draft",it)},restore={copy.readText("draft",it)})) { mutableStateOf("") }
    return remember(text,copy) {RoomDraft(text) { app.appScope.launch { copy.clear() } }}
}
/** Another tab asks before it drops what is typed here, as with the app's other forms. */
@Composable internal fun RoomGuard(s:RoomsSession,a:ScreenActions,d:RoomDraft,kind:String){
    var wasOpen by rememberSaveable {mutableStateOf(false)}
    LaunchedEffect(d.open) { if(wasOpen && !d.open) a.forgetError(); wasOpen=d.open }
    if(d.open && s.active.canEdit) GuardForm("$kind|${d.form}",s.space.id,makes=null,unsaved=d.dirty||a.busy,photos=false,
        leave=d::close,saving=a.busy)
}
/** Closes the form whose save ended, also when the phone was turned meanwhile. */
@Composable internal fun CloseWhenSaved(a:ScreenActions,d:RoomDraft){
    LaunchedEffect(a.finished) {
        val done=a.finished ?: return@LaunchedEffect
        if(d.open && d.form==done.form) d.close()
        a.taken()
    }
}
/** [label] and [shown] say a field and a stored value of it the way the form does. */
@Composable internal fun FormControls(d:RoomDraft,actions:ScreenActions,label:(String)->String,shown:(String,String)->String,
    save:(EditAnswers)->Unit,enabled:Boolean,remove:(()->Unit)?=null) {
    val q=actions.question
    val resources=LocalResources.current
    val words=object:EditWords {
        override fun heading(unit:EditUnit)=unit.fields.joinToString { label(it) }
        override fun value(unit:EditUnit,values:JsonObject)=unit.fields.mapNotNull { field ->
            (values[field] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { shown(field,it) }
        }.joinToString(" · ").ifBlank {null}
        override fun reason(reason:Any)=resources.getString(if(reason==RoomReadingProblem.NeedsValue)
            R.string.room_readings_reading_needs_value else R.string.rooms_try_again)
    }
    val submit = { save(q.answers) }
    SideEffect {actions.formOpened(d.form)}
    var exit by rememberSaveable {mutableStateOf(false)}
    var del by rememberSaveable {mutableStateOf(false)}
    val close = { if(!actions.busy) { if(d.dirty) exit=true else d.close() } }
    RoomBackWhile(true,close)
    NewerVersion(q,words,!actions.busy,submit,{if(!actions.busy)d.close()})
    PrimaryButton(stringResource(R.string.r7_save), enabled && !actions.busy, submit)
    RoomTextButton(onClick=close,enabled=!actions.busy){Text(stringResource(R.string.r7_cancel))}
    if(remove!=null) RoomTextButton(onClick={del=true},enabled=!actions.busy){Text(stringResource(R.string.r7_remove))}
    if(del) AlertDialog(onDismissRequest={del=false},text={Text(stringResource(R.string.r7_remove)+"?")},
        confirmButton={RoomTextButton(onClick={del=false;remove?.invoke()}){Text(stringResource(R.string.r7_remove))}},
        dismissButton={RoomTextButton(onClick={del=false}){Text(stringResource(R.string.r7_cancel))}})
    if(exit) LeaveDialog(stay={exit=false},leave={exit=false;d.close()})
}
/** Also check the live lock in the callback: a queued IME event may arrive before recomposition disables the field. */
@Composable internal fun BoxField(d:RoomDraft,name:String,label:String,limit:Int=Int.MAX_VALUE,actions:ScreenActions?=null,
    number:Boolean=false,problem:String?=null){
    OutlinedTextField(value=d.values[name].orEmpty(),onValueChange={if(actions?.busy!=true && it.length<=limit)d.set(name,it)},
        label={Text(label)},modifier=Modifier.fillMaxWidth().semantics { if(problem!=null) error(problem) },
        singleLine=name!="notes",enabled=actions?.busy!=true,isError=problem!=null,
        supportingText=problem?.let { { Text(it,Modifier.live()) } },
        keyboardOptions=if(number)KeyboardOptions(keyboardType=KeyboardType.Decimal) else KeyboardOptions.Default)
}

@Composable internal fun RadioRow(label:String,picked:Boolean,actions:ScreenActions,click:()->Unit){
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).selectable(selected=picked,enabled=!actions.busy,
        role=Role.RadioButton,onClick={if(!actions.busy)click()}),
        verticalAlignment=Alignment.CenterVertically){ RadioButton(picked,onClick=null,enabled=!actions.busy); Spacer(Modifier.width(10.dp));Text(label) }
}
