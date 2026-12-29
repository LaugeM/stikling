package app.stikling.crosses

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.compare.CrossComparison
import app.stikling.core.compare.ComparePhrase
import app.stikling.core.crosses.InvalidBreedingFields
import app.stikling.core.crosses.BreedingPages
import app.stikling.core.edits.AskFirst
import app.stikling.edits.FormQuestion
import kotlinx.coroutines.*
import kotlinx.datetime.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal class BreedingWords(private val context: android.content.Context, val language: String) : ComparePhrase {
    private val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.forLanguageTag(language))
    fun day(value: String?) = value?.let { runCatching { java.time.LocalDate.parse(it).format(dateFormat) }.getOrDefault(it) }
    override fun get(name: String,count: Int?,args: List<String>): String {
        val key=if(count == null) name else name + if(count==1) "_One" else "_Other"
        val id = breedingTextIds[key] ?: breedingTextIds[name] ?: breedingTextIds.getValue("NotSaid")
        val raw=context.getString(id)
        return Regex("""\{(\d+)(?::[^}]+)?}""").replace(raw) { args.getOrNull(it.groupValues[1].toInt()) ?: it.value }
    }
    fun t(key: String,vararg args: Any?) = get(key,null,args.map { it?.toString().orEmpty() })
}

internal class BreedingUi(val app: StiklingApplication, val session: BreedingSession, val route: BreedingRoute,
    val p: BreedingPages, val compare: CrossComparison?, val w: BreedingWords,
    val open: (String)->Unit, val back: ()->Unit, val job: BreedingJob, val run: (suspend ()->Unit,()->Unit)->Unit) {
    val now get() = session.today
    fun t(key: String,vararg args: Any?) = w.t(key,*args)
}
internal class BreedingJob(val question: FormQuestion = FormQuestion()) {
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
}
/** As on other Stikling forms, the conflict question and partial picks belong to a page ViewModel. */
internal class BreedingFormModel : ViewModel() {
    val question = FormQuestion()
}

@Composable
internal fun breedingJob(active: ActiveRecords, route: BreedingRoute): BreedingJob {
    val model: BreedingFormModel = viewModel(key = "breeding|${active.space.id}|${active.hashCode()}|$route")
    return remember(model) { BreedingJob(model.question) }
}

@Composable
internal fun BreedingPage(app: StiklingApplication, active: ActiveRecords, revision: Long, route: BreedingRoute,
                         onOpen: (String)->Unit, onBack: ()->Unit) = key(active.person.id,active.space.id,active.login!=null,active.role?.name,route) {
    val lang=stringResource(R.string.today_language)
    val ctx=LocalContext.current
    val w=remember(ctx,lang){ BreedingWords(ctx,lang) }
    if(route.name.endsWith("Edit") && !active.canEdit) {
        Column(Modifier.fillMaxSize().padding(16.dp)) { Heading(w.t("ReadOnly")); Command(w.t("Back"),click=onBack) }
        return@key
    }
    val scope=rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    val job=breedingJob(active,route)
    var data by remember(active,lang) { mutableStateOf<Pair<BreedingSession,BreedingPages>?>(null) }
    var comp by remember(active,lang) { mutableStateOf<CrossComparison?>(null) }
    var failed by remember { mutableStateOf(false) }
    LifecycleStartEffect(active,route){ tick++; onStopOrDispose {} }
    LaunchedEffect(active,route,lang,revision,tick) {
        try {
            val result=withContext(Dispatchers.IO){
                val s=BreedingSession(app.records.open(),active,lang,{app.sync.state.value.active==active},{app.sync.localWrite(active)})
                val read=s.load()
                Triple(s,read,if(route.name in setOf("compare","pair")) s.compare(route.name=="compare") else null)
            }
            ensureActive()
            if(app.sync.state.value.active!=active) { data=null; failed=true } else {
                data=result.first to result.second; comp=result.third; failed=false
            }
        } catch(e: CancellationException){ throw e } catch(_: Exception){ failed=true }
    }
    val run: (suspend ()->Unit,()->Unit)->Unit = { action,done ->
        if(!job.busy) {
            job.busy=true; job.error=null
            scope.launch {
                try{
                    withContext(Dispatchers.IO){action()}
                    if(app.sync.state.value.active==active){ job.question.clear(); tick++; done() }
                } catch(e: CancellationException){ throw e } catch(e: AskFirst){job.question.ask(e.question)}
                catch(e: InvalidBreedingFields){job.error=e.keys.joinToString("\n"){ w.t(errorKey(it)) }}
                catch(_: Exception){job.error=w.t("SaveError",w.t("TryAgain"));tick++}
                finally {job.busy=false}
            }
        }
    }
    val read=data
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        if(read==null) {
            Text(if(failed) w.t("ReadError") else w.t("Loading"))
            if(failed) Command(w.t("TryAgain")){tick++}
            Command(w.t("Back"),!job.busy,onBack)
        } else {
            if(failed){Text(w.t("ReadError"));Command(w.t("TryAgain")){tick++}}
            val ui=BreedingUi(app,read.first,route,read.second,comp,w,onOpen,onBack,job,run)
            if(!route.name.endsWith("Edit") && route.name!="lot") Command(w.t("Back"),!job.busy,onBack)
            job.error?.let { Text(it,Modifier.semantics { liveRegion=LiveRegionMode.Polite },color=MaterialTheme.colorScheme.error) }
            when(route.name){
                "crosses","lots","pollen" -> BreedingLists(ui)
                "cross" -> CrossDetails(ui)
                "pair","compare" -> Comparisons(ui)
                "lot" -> LotDetails(ui)
                else -> BreedingEdit(ui)
            }
        }
    }
}

@Composable internal fun Heading(text: String){Text(text,Modifier.semantics { heading() }, style=MaterialTheme.typography.titleLarge)}
@Composable internal fun Command(text:String,enabled:Boolean=true, click:()->Unit){
    OutlinedButton(onClick=click,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){Text(text)}
}
@Composable internal fun Fact(label:String,value:String?){if(!value.isNullOrBlank()) Text(label + ": " +value)}
@Composable internal fun Confirm(title:String, yes:String, no:String, onYes:()->Unit,onNo:()->Unit){
    AlertDialog(onDismissRequest=onNo,text={Text(title)},confirmButton={TextButton(onClick=onYes){Text(yes)}},
        dismissButton={TextButton(onClick=onNo){Text(no)}})
}
internal fun errorKey(key: String) = mapOf("future" to "ErrFuture","count" to "ErrCount","amount" to "ErrAmount",
    "need_pod_parent" to "ErrNeedPodParent","need_pollen_parent" to "ErrNeedPollenParent","ripe_before_pollinated" to "ErrRipeBeforePollinated",
    "lot_needs_name" to "ErrLotNeedsName","test_needs_lot" to "ErrTestNeedsLot","test_sown" to "ErrTestSown","test_came_up" to "ErrTestCameUp",
    "pollen_needs_plant" to "ErrPollenNeedsPlant","used_before_collected" to "ErrUsedBeforeCollected","amount_too_long" to "ErrAmountTooLong")[key] ?: "SaveError"
