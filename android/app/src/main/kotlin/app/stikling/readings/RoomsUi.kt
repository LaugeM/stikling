package app.stikling.readings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.*
import app.stikling.R
import app.stikling.core.edits.*
import app.stikling.core.storage.RawRecord
import app.stikling.edits.*
import app.stikling.problems.BackButton
import app.stikling.problems.Page
import app.stikling.problems.PrimaryButton
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

/** Scope is cancelled when switching sign-in, collection, role or route. Check the same identity again at commit. */
@Composable
internal fun RoomsHost(collection:CollectionView,route:String,back:()->Unit,defaultParent:String,
    content:@Composable (RoomsSession, ScreenActions, String)->Unit) {
    val app=LocalContext.current.applicationContext as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val active=sync.active?.takeIf { it.space==collection.space }
    val language=stringResource(R.string.today_language)
    key(route,active?.sheetOwner,active?.role?.name,active?.canEdit) {
        Page {
            var formBack by remember { mutableStateOf<(() -> Unit)?>(null) }
            val parent = remember { mutableStateOf<String?>(null) }
            CompositionLocalProvider(RoomBack provides { f -> formBack=f }, RoomParentName provides parent) {
                BackButton(parent.value ?: defaultParent, stringResource(R.string.r7_back)) { formBack?.invoke() ?: back() }
                if(active!=null) {
                    var session by remember(active) { mutableStateOf<RoomsSession?>(null) }
                    var failed by remember(active) { mutableStateOf(false) }
                    var retry by remember(active) { mutableIntStateOf(0) }
                    LaunchedEffect(active,retry) {
                        failed=false
                        try {
                            if (app.sync.state.value.active!=active || !app.sync.isSignedIn(active)) return@LaunchedEffect
                            val store=withContext(Dispatchers.IO) { app.records.open() }
                            if (app.sync.state.value.active==active && app.sync.isSignedIn(active)) session=RoomsSession(store,active,
                                { app.sync.state.value.active==active && app.sync.isSignedIn(active) },{ app.sync.localWrite(active) })
                        } catch(e:CancellationException){throw e} catch(_:Exception){ failed=true }
                    }
                    val s=session
                    if(s!=null) {
                        val scope=rememberCoroutineScope()
                        val a=remember(s,scope){ ScreenActions(scope,s.current) }
                        if(a.error) Text(stringResource(R.string.plant_form_not_saved),Modifier.live())
                        content(s,a,language)
                    } else if(failed) RetryRoom { retry++ } else CircularProgressIndicator()
                } else Text(stringResource(R.string.rooms_failed),Modifier.live())
            }
        }
    }
}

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
internal class ScreenActions(private val scope:CoroutineScope,private val current:()->Boolean) {
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf(false); private set
    var refresh by mutableIntStateOf(0); private set
    fun run(question:FormQuestion?=null,done:()->Unit={},work:suspend ()->Unit){
        if(busy || !current()) return
        busy=true;error=false
        scope.launch {
            try { withContext(Dispatchers.IO){check(current());work()}; if(current()){refresh++;done()} }
            catch(e:CancellationException){throw e}
            catch(e:AskFirst){if(question!=null) question.ask(e.question) else error=true}
            catch(_:Exception){error=true}
            finally{busy=false}
        }
    }
}
@Composable internal fun <T> Snapshot(s:RoomsSession, revision:Long, refresh:Int, locale:String,
    read:suspend ()->T?, show:@Composable (T?)->Unit) {
    var data by remember(s,locale){ mutableStateOf<T?>(null) }
    var filled by remember(s,locale){ mutableStateOf(false) }; var failed by remember(s,locale){ mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(s,locale,revision,refresh,retry) {
        failed=false
        try { val next=withContext(Dispatchers.IO){read()}; if(s.current()){data=next;filled=true} }
        catch(e:CancellationException){throw e} catch(_:Exception){failed=true}
    }
    if(failed) RetryRoom {retry++} else if(filled) show(data) else CircularProgressIndicator()
}

internal fun JsonObject.box(field:String)=(this[field] as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun strings(m:Map<String,String>)=JsonObject(m.mapValues {JsonPrimitive(it.value)})
internal class RoomDraft(private val state:MutableState<String>){
    val open get()=state.value.isNotEmpty()
    val data get()=Json.parseToJsonElement(state.value).jsonObject
    val id get()=data.box("id")
    val existing get()=data["raw"]!=JsonNull
    val values get()=data.getValue("values").jsonObject.mapValues {it.value.jsonPrimitive.content}
    val initial get()=data.getValue("initial").jsonObject
    fun raw(s:RoomsSession,kind:String)=data["raw"]?.jsonPrimitive?.contentOrNull?.let {RawRecord.read(s.space,kind,it)}
    fun start(record:RawRecord?, values:Map<String,String>, units:String="") {
        state.value=buildJsonObject {
            put("id",record?.key?.id ?: UUID.randomUUID().toString());put("raw",JsonPrimitive(record?.json))
            put("units",units);put("values",strings(values));put("initial",strings(values))
        }.toString()
    }
    val dirty get()=open && data["values"]!=data["initial"]
    fun set(field:String,v:String){ state.value=JsonObject(data+("values" to strings(values+(field to v)))).toString() }
    fun close(){state.value=""}
}
@Composable internal fun rememberRoomDraft():RoomDraft{
    val token=rememberSaveable {UUID.randomUUID().toString()}
    val root=LocalContext.current.noBackupFilesDir
    val copy=remember(token,root) { SheetCopy(File(root,"room-sheets"),token) }
    val text=rememberSaveable(stateSaver=Saver<String,String>(save={copy.saveText("draft",it)},restore={copy.readText("draft",it)})) { mutableStateOf("") }
    return remember(text) {RoomDraft(text)}
}
@Composable internal fun FormControls(d:RoomDraft,actions:ScreenActions,labels: Map<String,Int>,save:(EditAnswers)->Unit,
    enabled:Boolean,remove:(()->Unit)?=null) {
    val q=remember(d.id) {FormQuestion()}
    val ctx=LocalContext.current
    val words=remember(ctx,labels){object:EditWords {
        override fun heading(unit:EditUnit)=unit.fields.joinToString { labels[it]?.let { id -> ctx.getString(id) } ?: it }
        override fun value(unit:EditUnit,values:JsonObject)=unit.fields.mapNotNull { (values[it] as? JsonPrimitive)?.contentOrNull }.joinToString(" · ").ifBlank {null}
        override fun reason(reason:Any)=ctx.getString(R.string.rooms_try_again)
    }}
    val submit = { save(q.answers) }
    // AskFirst is routed to this instance by the submit callback's question.
    val outer=RoomQuestions.current
    SideEffect {outer.value=q}
    var exit by rememberSaveable {mutableStateOf(false)}
    var del by rememberSaveable {mutableStateOf(false)}
    val close = { if(!actions.busy) { if(d.dirty) exit=true else d.close() } }
    RoomBackWhile(true,close)
    NewerVersion(q,words,!actions.busy,submit,{if(!actions.busy)d.close()})
    PrimaryButton(stringResource(R.string.r7_save), enabled && !actions.busy, submit)
    RoomTextButton(onClick=close,enabled=!actions.busy){Text(stringResource(R.string.r7_cancel))}
    if(remove!=null) RoomTextButton(onClick={del=true},enabled=!actions.busy){Text(stringResource(R.string.r7_remove))}
    if(del || exit) AlertDialog(onDismissRequest={del=false;exit=false},
        text={Text(if(del)stringResource(R.string.r7_remove)+"?" else stringResource(R.string.plant_form_leave_title))},
        confirmButton={RoomTextButton(onClick={if(del){del=false;remove?.invoke()}else{exit=false;d.close()}}){
            Text(stringResource(if(del)R.string.r7_remove else R.string.photos_discard))}},
        dismissButton={RoomTextButton(onClick={del=false;exit=false}){Text(stringResource(R.string.r7_cancel))}})
}
internal val RoomQuestions=staticCompositionLocalOf<MutableState<FormQuestion?>> {error("Form host required")}
/** Also check the live lock in the callback: a queued IME event may arrive before recomposition disables the field. */
@Composable internal fun BoxField(d:RoomDraft,name:String,label:String,limit:Int=Int.MAX_VALUE,actions:ScreenActions?=null){
    OutlinedTextField(value=d.values[name].orEmpty(),onValueChange={if(actions?.busy!=true && it.length<=limit)d.set(name,it)},
        label={Text(label)},modifier=Modifier.fillMaxWidth(),singleLine=name!="notes",enabled=actions?.busy!=true)
}

@Composable internal fun RadioRow(label:String,picked:Boolean,actions:ScreenActions,click:()->Unit){
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).selectable(selected=picked,enabled=!actions.busy,
        role=Role.RadioButton,onClick={if(!actions.busy)click()}),
        verticalAlignment=Alignment.CenterVertically){ RadioButton(picked,onClick=null,enabled=!actions.busy); Spacer(Modifier.width(10.dp));Text(label) }
}
