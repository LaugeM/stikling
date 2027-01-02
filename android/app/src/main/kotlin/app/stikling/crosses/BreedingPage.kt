package app.stikling.crosses

import app.stikling.displayFormats
import androidx.compose.material3.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.compare.ComparePhrase
import app.stikling.core.compare.CrossComparison
import app.stikling.core.crosses.BreedingPages
import app.stikling.core.crosses.InvalidBreedingFields
import app.stikling.core.crosses.SeedRecordKind
import app.stikling.core.storage.RawRecord
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditsDontFit
import app.stikling.edits.FormQuestion
import app.stikling.problems.Page
import app.stikling.problems.Title
import java.util.Locale
import kotlinx.coroutines.*

internal class BreedingWords(private val context: android.content.Context, val language: String) : ComparePhrase {
    private val dateFormat = displayFormats.fullDate(Locale.forLanguageTag(language))
    fun parentElsewhere(name: String, owner: String?): String =
        if (owner == null) context.getString(R.string.plant_form_parent_not_yours, name)
        else context.getString(R.string.plant_form_parent_lives_with, name, owner)
    fun day(value: String?) = value?.let { runCatching { java.time.LocalDate.parse(it).format(dateFormat) }.getOrDefault(it) }
    override fun get(name: String,count: Int?,args: List<String>): String {
        val key=if(count == null) name else name + if(count==1) "_One" else "_Other"
        val id = breedingTextIds[key] ?: breedingTextIds[name] ?: breedingTextIds.getValue("NotSaid")
        val raw=context.getString(id)
        return Regex("""\{(\d+)(?::[^}]+)?\}""").replace(raw) { args.getOrNull(it.groupValues[1].toInt()) ?: it.value }
    }
    fun t(key: String,vararg args: Any?) = get(key,null,args.map { it?.toString().orEmpty() })
}

internal class BreedingUi(val app: StiklingApplication, val session: BreedingSession, val route: BreedingRoute,
    val p: BreedingPages, val compare: CrossComparison?, val w: BreedingWords,
    val open: (String)->Unit, val back: ()->Unit, val job: BreedingJob, val run: (suspend ()->Unit,()->Unit)->Unit,
    val removed: ()->Unit = back) {
    val now get() = session.today
    fun t(key: String,vararg args: Any?) = w.t(key,*args)
}
internal class BreedingJob(val question: FormQuestion = FormQuestion()) {
    var busy by mutableStateOf(false)
    private var message by mutableStateOf<String?>(null)
    /** Counts the errors, so the same one twice in a row is shown again. */
    var errors by mutableIntStateOf(0)
        private set
    var error: String?
        get() = message
        set(value) {
            message = value
            if (value != null) errors++
        }
    var amountError by mutableStateOf<String?>(null)
    var nextDelete by mutableStateOf<RawRecord?>(null)
}
internal class BreedingOriginModel : ViewModel() {
    val handoff = BreedingOrigin()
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
                         onOpen: (String)->Unit, onBack: ()->Unit, onRemoved: ()->Unit = onBack) = key(active.person.id,active.space.id,active.login!=null,active.role?.name,route) {
    val lang = stringResource(R.string.today_language)
    // Keep only the title of the page that opened this one, never a second navigation stack.
    // The title survives recreation with the destination; collection, role and language scope the handoff.
    val originModel: BreedingOriginModel = viewModel(key = "breeding-origin|${active.person.id}|${active.space.id}|${active.login != null}|${active.role?.name}|$lang")
    val origin = originModel.handoff
    val arrivedWith = remember(route, origin) { origin.pending }
    val from = rememberSaveable(route, lang) { origin.takeTitle(breedingLocalPath(route.name, route.id), arrivedWith) }
    DisposableEffect(route, origin) { origin.settled(arrivedWith); onDispose {} }
    val parent = LocalBreedingParentTitle.current ?: from.takeIf(String::isNotEmpty)
    CompositionLocalProvider(LocalBreedingParentTitle provides parent) {
        BreedingContent(app, active, revision, route, lang, origin, onOpen, onBack, onRemoved)
    }
}

@Composable
private fun BreedingContent(
    app: StiklingApplication, active: ActiveRecords, revision: Long, route: BreedingRoute, lang: String,
    origin: BreedingOrigin, onOpen: (String) -> Unit, onBack: () -> Unit, onRemoved: () -> Unit,
) {
    val ctx=LocalContext.current
    val deleteFailed=stringResource(R.string.away_edit_delete_failed)
    val w=remember(ctx,lang){ BreedingWords(ctx,lang) }
    if(route.name.endsWith("Edit") && !active.canEdit) {
        Page { BreedingBack(route, w, null, true, onBack = onBack); Title(w.t("ReadOnly")) }
        return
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
                val read=s.load(withCovers = route.name in setOf("cross", "lot"))
                Triple(s,read,if(route.name in setOf("compare","pair")) s.compare(route.name=="compare") else null)
            }
            ensureActive()
            if(app.sync.state.value.active!=active) { data=null; failed=true } else {
                data=result.first to result.second; comp=result.third; failed=false
            }
        } catch(e: CancellationException){ throw e } catch(_: Exception){ failed=true }
    }
    fun fieldError(key: String) = when (key) {
        "flowersPollinated", "podsSet" -> w.t("TypeCount", w.t(fieldLabel(SeedRecordKind.Cross, key)))
        else -> w.t(errorKey(key))
    }
    val run: (suspend ()->Unit,()->Unit)->Unit = { action,done ->
        if(!job.busy) {
            job.busy=true; job.error=null; job.amountError=null
            scope.launch {
                try{
                    withContext(Dispatchers.IO){action()}
                    if(app.sync.state.value.active==active){ job.question.clear(); tick++; done() }
                } catch(e: CancellationException){ throw e } catch(e: AskFirst){job.question.ask(e.question)}
                catch(e: InvalidBreedingFields){
                    val amount = e.keys.firstOrNull { it == "amount" || it == "amount_grouped" }
                    if (amount != null) job.amountError = w.t(errorKey(amount))
                    job.error = e.keys.filterNot { it == amount }.joinToString("\n", transform = ::fieldError).ifEmpty { null }
                }
                catch(e: EditsDontFit) { job.error = e.reasons.joinToString("\n") { fieldError(it.toString()) } }
                catch(e: BreedingDeleteFailed) {
                    job.nextDelete = (e.cause as? DeleteChanged)?.latest
                    job.error = when (e.kind) {
                        SeedRecordKind.Cross -> w.t("DeleteError", w.t("TryAgain"))
                        SeedRecordKind.Test -> w.t("TestDeleteError", w.t("TryAgain"))
                        else -> deleteFailed
                    }
                    tick++
                }
                catch(_: Exception){job.error=w.t("SaveError",w.t("TryAgain"));tick++}
                finally {job.busy=false}
            }
        }
    }
    val read=data
    // Give loading its own scroll state. Its short content would clamp the restored offset to zero.
    if (read == null) {
        Page {
            BreedingBack(route, w, null, !job.busy, onBack = onBack)
            Text(if(failed) w.t("ReadError") else w.t("Loading"))
            if(failed) Command(w.t("TryAgain")){tick++}
        }
        return
    }
    Page {
        if(failed){Text(w.t("ReadError"));Command(w.t("TryAgain")){tick++}}
        val titleBeforeForm = LocalBreedingParentTitle.current
        val open: (String) -> Unit = { path ->
            // The host replaces a completed new form with its detail. Back skips the now-closed form.
            val source = if (route.id == null && route.name in setOf("crossEdit", "lotEdit"))
                titleBeforeForm ?: w.t(if (route.name == "lotEdit") "LotsTitle" else "LogTitle")
            else route.pageTitle(read.second, w)
            // Returning to an existing cross must preserve that page's own parent title.
            if (!returningToComparedCross(breedingLocalPath(route.name, route.id), path)) origin.note(path, source)
            onOpen(path)
        }
        val ui=BreedingUi(app,read.first,route,read.second,comp,w,open,onBack,job,run,onRemoved)
        if(!route.name.endsWith("Edit") && route.name!="lot") ui.PageBack(!job.busy)
        job.error?.let { JobError(it,job.errors, focus = job.amountError == null) }
        when(route.name){
            "crosses","lots","pollen" -> BreedingLists(ui)
            "cross" -> CrossDetails(ui)
            "pair","compare" -> Comparisons(ui)
            "lot" -> LotDetails(ui)
            else -> BreedingEdit(ui)
        }
    }
}

/** Stands at the top of the page, while the button that was pressed is often at the bottom of a long form. */
@Composable private fun JobError(text: String, count: Int, focus: Boolean) {
    val show = remember { BringIntoViewRequester() }
    LaunchedEffect(count, focus) { if (focus) show.bringIntoView() }
    Text(text, Modifier.bringIntoViewRequester(show).semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
}

@Composable internal fun Fact(label:String,value:String?){if(!value.isNullOrBlank()) Text(label + ": " +value)}
@Composable internal fun Confirm(title:String, yes:String, no:String, onYes:()->Unit,onNo:()->Unit){
    AlertDialog(onDismissRequest=onNo,text={Text(title)},confirmButton={TextButton(onClick=onYes){Text(yes)}},
        dismissButton={TextButton(onClick=onNo){Text(no)}})
}
internal fun errorKey(key: String) = mapOf("future" to "ErrFuture","count" to "ErrCount","amount" to "ErrAmount","amount_grouped" to "NumberGrouped",
    "need_pod_parent" to "ErrNeedPodParent","need_pollen_parent" to "ErrNeedPollenParent","ripe_before_pollinated" to "ErrRipeBeforePollinated",
    "lot_needs_name" to "ErrLotNeedsName","test_needs_lot" to "ErrTestNeedsLot","test_sown" to "ErrTestSown","test_came_up" to "ErrTestCameUp",
    "pollen_needs_plant" to "ErrPollenNeedsPlant","used_before_collected" to "ErrUsedBeforeCollected","amount_too_long" to "ErrAmountTooLong")[key] ?: "SaveError"
