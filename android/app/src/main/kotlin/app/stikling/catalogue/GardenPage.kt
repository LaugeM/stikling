package app.stikling.catalogue

import app.stikling.LocalMenuLabel
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import app.stikling.core.settings.DateStyle
import app.stikling.core.sync.guid
import app.stikling.problems.BackButton
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Page
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import app.stikling.plants.DiaryText
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.*
import app.stikling.R
import app.stikling.core.feeds.*
import androidx.compose.runtime.saveable.Saver
import app.stikling.edits.SheetCopy
import app.stikling.edits.sheetOwner
import app.stikling.plants.OpenPages
import app.stikling.plantform.GuardForm
import app.stikling.plantform.rememberOpenForms
import app.stikling.plantform.LocalOpenForms
import java.util.UUID
import kotlinx.serialization.json.*

/** The form is one versioned, saveable wire envelope (source + edited values + stable request), never a stored row. */
internal class GardenUi(
    val owner: GardenOwner, val data: GardenData, val model: GardenModel, val language: String,
    val form: JsonObject?, val shownId: String?, private val openPlant: (String) -> Unit, private val measurement: JsonObject,
    private val keepMeasurement: (JsonObject) -> Unit, private val show: (JsonObject?) -> Unit,
) {
    fun plant(id: String) = openPlant(id.lowercase())
    fun day(value: String) = dayText(value,language,data.dateStyle)
    val editor get() = owner.active.canEdit
    val saving get() = model.saving(owner)
    val op get() = form?.txt("op").orEmpty()
    val request get() = requireNotNull(form).txt("request")
    val source get() = form?.get("source") as? JsonObject ?: emptyForm
    val draft get() = form?.get("draft") as? JsonObject ?: emptyForm
    val start get() = form?.get("start") as? JsonObject ?: emptyForm
    fun open(op: String, src: JsonObject = emptyForm, values: JsonObject = emptyForm, shownMixings: JsonArray? = null) {
        if (!saving) {
            model.clear(owner)
            val actual=if(op=="measure"||op=="soilMeasure") JsonObject(values+measurement) else values
            val form = formFor(op,src,actual)
            // A batch can hold years of top-ups. Keep the immutable deletion snapshot once,
            // outside both copies of the editable fields, in the existing file-backed envelope.
            val next = if (shownMixings == null) form else form.with("shownMixings",shownMixings)
            model.question.opened(next.txt("request")); show(next)
        }
    }
    fun set(values: JsonObject) {
        if (!saving) {
            if(op=="measure"||op=="soilMeasure") keepMeasurement(JsonObject(values.filterKeys { it=="volume" || it=="unit" }))
            show(form?.with("draft",values))
        }
    }
    fun set(k: String,v: JsonElement) = set(draft.with(k,v))
    val currentMix: JsonObject?
        get() {
            val id = guid(source.txt("id")) ?: return null
            return if (owner.page == FeedCatalogue.TreatmentRecipe)
                data.recipes?.recipes?.firstOrNull { guid(it.recipe.txt("id")) == id }?.recipe
            else data.feeds?.feeds?.firstOrNull { guid(it.feed.txt("id")) == id }?.feed
        }
    fun reviewMix(current: JsonObject) {
        if (saving || op != "measure" || guid(current.txt("id")) != guid(source.txt("id"))) return
        model.clear(owner)
        show(form?.with("source",current))
    }
    fun skip() { if (!saving) { model.clear(owner);show(null) } }
    fun submit(operation: suspend GardenSession.() -> Unit) {
        if (!saving && editor) model.write(owner,request,operation)
    }
    fun submitWithResult(operation: suspend GardenSession.() -> GardenSave) {
        if (!saving && editor) model.writeWithResult(owner,request,operation)
    }
}

@Composable
internal fun CataloguePage(collection: CollectionView,page: FeedCatalogue,back: () -> Unit,
                          list: @Composable (GardenUi) -> Unit, sheet: @Composable (GardenUi) -> Unit, backLabel: Int = LocalMenuLabel.current, shownId: String? = null) {
    val pageTitle = when (page) {
        FeedCatalogue.Feed -> R.string.feeds_feeds_title
        FeedCatalogue.Product -> R.string.feeds_products_title
        FeedCatalogue.TreatmentRecipe -> R.string.feeds_treat_recipes_link
        FeedCatalogue.SoilMix -> R.string.soil_mixes_mixes_title
        FeedCatalogue.TreatmentPlan -> error("Treatment plans have their own screen")
    }
    val introduction = when (page) {
        FeedCatalogue.Feed -> R.string.feeds_feeds_intro
        FeedCatalogue.Product -> R.string.feeds_products_intro
        FeedCatalogue.TreatmentRecipe -> R.string.feeds_recipes_intro
        FeedCatalogue.SoilMix -> R.string.soil_mixes_mixes_intro
        FeedCatalogue.TreatmentPlan -> error("Treatment plans have their own screen")
    }
    val app = LocalContext.current.applicationContext as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val active = sync.active?.takeIf { it.space == collection.space } ?: return
    if (!active.canEdit && page in listOf(FeedCatalogue.Product,FeedCatalogue.SoilMix)) {
        LaunchedEffect(active) { back() };return
    }
    RecordsPage(active) {
        val scopeKey = active.sheetOwner + ":" + page.name
        key(scopeKey) {
            val owner = GardenOwner(active,page)
            val model: GardenModel = viewModel(key="catalogue:"+scopeKey,factory=GardenModel.Factory)
            val lang = stringResource(R.string.today_language)
            val labels = FeedScreenLabels(listOf(R.string.feeds_ingredient_isopropyl_alcohol,R.string.feeds_ingredient_dish_soap,
                R.string.feeds_ingredient_neem_oil,R.string.feeds_ingredient_insecticidal_soap,
                R.string.feeds_ingredient_hydrogen_peroxide).map { stringResource(it) },
                stringResource(R.string.today_name_unknown_plant),stringResource(R.string.wishes_wish_unnamed))
            val soilNames=listOf(R.string.supplies_supplies_ingredient_potting_soil,R.string.supplies_supplies_ingredient_perlite,
                R.string.prop_medium_leca,R.string.supplies_supplies_ingredient_bark,R.string.supplies_supplies_ingredient_pumice,
                R.string.supplies_supplies_ingredient_coco_coir,R.string.supplies_supplies_ingredient_sphagnum,
                R.string.supplies_supplies_ingredient_worm_castings,R.string.supplies_supplies_ingredient_sand,
                R.string.supplies_supplies_ingredient_charcoal).map { stringResource(it) }
            var tryRead by remember { mutableIntStateOf(0) }
            LaunchedEffect(owner,lang,collection.revision,tryRead) { model.load(owner,lang,labels,soilNames) }
            var measurement by rememberSaveable(scopeKey) { mutableStateOf("{}") }
            val token = rememberSaveable(scopeKey) { UUID.randomUUID().toString() }
            val cache = remember(scopeKey, token) { SheetCopy(SheetCopy.folder(app.noBackupFilesDir, active.person), token) }
            fun textSaver(part: String) = Saver<String, String>(
                save = { cache.saveText(part,it) }, restore = { cache.readText(part,it) },
            )
            val wireSaver = remember(cache) { textSaver("draft") }
            var savedWire by rememberSaveable(scopeKey, stateSaver=wireSaver) { mutableStateOf("") }
            val form=remember(savedWire) { savedWire.takeIf { it.isNotEmpty() }?.let { Json.parseToJsonElement(it).jsonObject } }
            LaunchedEffect(form?.txt("request")) { form?.let { model.question.opened(it.txt("request")) } }
            // The saved name and dose list can be large. Keep them out of the activity bundle
            // on the same terms as the draft, with a different slot so neither can replace it.
            val noticeSaver = remember(cache) { textSaver("shown") }
            var mixedWire by rememberSaveable(scopeKey, stateSaver=noticeSaver) { mutableStateOf("") }
            val mixed = remember(mixedWire) { mixedWire.takeIf { it.isNotEmpty() }?.let { Json.parseToJsonElement(it).jsonObject } }
            val receipt=model.saved(owner)
            LaunchedEffect(receipt) {
                if (receipt!=null) {
                    if (form?.txt("request") == receipt.request) {
                        receipt.result.mixNotice?.let { mixedWire = it.toString() }
                        savedWire = receipt.result.nextSheet?.toString().orEmpty()
                    }
                    model.acknowledge(owner);tryRead++
                }
            }
            val trouble=model.trouble(owner)
            // A pull can win after composition but before Save acquires its lock. Read again
            // so the still-open measuring sheet can offer the new version without a new draft.
            LaunchedEffect(form?.txt("request"),trouble) {
                if (form?.txt("op") in listOf("measure","removeBatch") && trouble in listOf(Trouble.Changed,Trouble.Gone)) tryRead++
            }
            var plantPages by rememberSaveable(scopeKey) { mutableStateOf(emptyList<String>()) }
            var leavingUnloaded by rememberSaveable(scopeKey) { mutableStateOf(false) }
            val busy=model.saving(owner)
            val dirty=form!=null && form["start"]!=form["draft"]
            val closeForm={ savedWire="";model.clear(owner) }
            val openForms = rememberOpenForms(listOfNotNull(form?.txt("request")), scopeKey)
            CompositionLocalProvider(LocalOpenForms provides openForms) {
                if(form!=null) GuardForm(form.txt("request"),collection.space.id,null,dirty,false,closeForm,saving=busy)
            }
            BackHandler(enabled=form==null && plantPages.isEmpty(),onBack=back)
            BackHandler(enabled=form!=null && model.data(owner)==null){
                if(!busy) { if(dirty) leavingUnloaded=true else closeForm() }
            }
            if(leavingUnloaded) LeaveDialog(stay={leavingUnloaded=false}) { leavingUnloaded=false;closeForm() }
            if(plantPages.isNotEmpty()){
                OpenPages(app,collection,plantPages,pageTitle){plantPages=it}
            } else {
                val data=model.data(owner)
                Page {
                    val destination = stringResource(if (form == null) backLabel else pageTitle)
                    if (busy) OutlineButton(destination, {}, enabled = false)
                    else BackButton(destination, {
                        if (form == null) back() else if (dirty) leavingUnloaded = true else closeForm()
                    })
                    Title(stringResource(pageTitle))
                    Muted(stringResource(introduction))
                    if (form == null && mixed != null && data != null) SavedMixNotice(page,mixed,lang,data.dateStyle)
                    if (trouble==Trouble.Read) {
                        Feedback(stringResource(R.string.problems_app_read_failed))
                        OutlineButton(stringResource(R.string.plants_retry),{tryRead++})
                    }
                    if(data==null && trouble!=Trouble.Read) CircularProgressIndicator()
                    if(data!=null) {
                        val ui=GardenUi(owner,data,model,lang,form,shownId,{ plantPages=listOf("plant:"+it) }, Json.parseToJsonElement(measurement).jsonObject,{measurement=it.toString()}) { next ->
                            if (next != null && next.txt("request") != form?.txt("request")) mixedWire = ""
                            savedWire=next?.toString().orEmpty()
                        }
                        list(ui)
                        if(form!=null) {
                            val dirty=ui.start!=ui.draft
                            val close={ savedWire="";model.clear(owner) }
                            key(ui.request) {
                                FormSheet(close=close,changed=dirty,saving=ui.saving) {
                                    Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
                                        verticalArrangement=Arrangement.spacedBy(10.dp)) {
                                        if (ui.op == "stock" && mixed != null) SavedMixNotice(page,mixed,lang,data.dateStyle)
                                        val measureChanged = ui.op == "measure" && ui.currentMix != ui.source
                                        if(trouble!=null && trouble!=Trouble.Read &&
                                            !(measureChanged && trouble in listOf(Trouble.Gone,Trouble.Changed))) {
                                            Feedback(stringResource(when(trouble) {
                                                Trouble.Gone -> R.string.garden_gone
                                                Trouble.Changed -> R.string.garden_changed
                                                Trouble.StockRecorded -> R.string.garden_stock_recorded
                                                Trouble.StockUncertain -> R.string.garden_stock_uncertain
                                                Trouble.LegacyIngredientRows -> R.string.garden_legacy_ingredient_rows
                                                else -> R.string.garden_save_failed
                                            }))
                                        }
                                        var discard by rememberSaveable { mutableStateOf(false) }
                                        // Every branch of a sheet places Cancel with its own actions, through FormButtons
                                        CompositionLocalProvider(LocalSheetCancel provides {
                                            OutlineButton(stringResource(R.string.cancel),{ if (dirty) discard=true else close() },enabled=!ui.saving)
                                        }) { sheet(ui) }
                                        if(discard) LeaveDialog(stay={discard=false}) { discard=false;close() }
                                        Spacer(Modifier.height(20.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun Header(text: String) = Heading(text)

/** Short buttons and chips sit side by side, and drop to the next line when there is no room. */
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun Wrap(content: @Composable () -> Unit) = FlowRow(Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }

private val LocalSheetCancel = staticCompositionLocalOf<@Composable () -> Unit> { {} }

/** The last row of a form: its own actions, then Cancel. */
@Composable internal fun FormButtons(actions: @Composable () -> Unit = {}) {
    val cancel = LocalSheetCancel.current
    Wrap { actions(); cancel() }
}

/** A plain number from the rules, with the decimal comma in Danish. */
@Composable internal fun localDecimal(plain: String) =
    if (stringResource(R.string.today_language) == "da") plain.replace('.', ',') else plain

@Composable internal fun catalogueNumbers(): DiaryText {
    val resources = LocalResources.current
    val language = stringResource(R.string.today_language)
    return remember(resources,language) { DiaryText(resources,language) }
}

/** Show the same short button on the card, but identify its target in TalkBack's actions. */
@Composable internal fun RemoveAction(target: String, dated: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    val description = stringResource(if (dated) R.string.garden_remove_dated else R.string.garden_remove_named, target)
    OutlineButton(stringResource(R.string.rooms_remove),click,Modifier.semantics { contentDescription = description },enabled)
}

@Composable private fun SavedMixNotice(page: FeedCatalogue, receipt: JsonObject, language: String, dates: DateStyle) {
    val name = receipt.txt("name")
    val water = catalogueNumbers().water(receipt.txt("litres"))
    val bottle = page == FeedCatalogue.TreatmentRecipe
    val message = if (receipt.txt("alreadySaved") == "true") {
        val day = dayText(receipt.txt("mixedOn"),language,dates)
        val lines = mutableListOf(stringResource(
            if (bottle) R.string.garden_bottle_already_saved else R.string.garden_can_already_saved, name,water,day))
        val litres = receipt.getValue("litres").jsonPrimitive
        for (dose in receipt.rows("doses")) lines += measuredDoseLine(dose,litres)
        lines.joinToString("\n")
    } else stringResource(if (bottle) R.string.garden_bottle_saved else R.string.feeds_can_saved,name,water)
    val target = remember { BringIntoViewRequester() }
    Box(Modifier.fillMaxWidth()) {
        Text(message,Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        // A large-text receipt can be taller than the screen. Scroll to its first line.
        Spacer(Modifier.size(1.dp).bringIntoViewRequester(target))
    }
    LaunchedEffect(message) { target.bringIntoView() }
}

@Composable internal fun CatalogueEmpty(title: Int, hint: Int) = Panel {
    Heading(stringResource(title))
    Muted(stringResource(hint))
}

@Composable internal fun CataloguePrimary(label: Int, enabled: Boolean, click: () -> Unit) =
    PrimaryButton(stringResource(label), enabled, click)

/** A search result scrolls its own card into view without opening its form or changing any data. */
@Composable internal fun CatalogueCard(ui: GardenUi, id: String, content: @Composable ColumnScope.() -> Unit) {
    val selected = guid(ui.shownId)?.let { it == guid(id) } == true
    val target = remember { BringIntoViewRequester() }
    // A long card can be taller than a large-text viewport. Bring its heading into view,
    // not its bottom half, and leave the card's remembered expansion state in place.
    Box(Modifier.fillMaxWidth().then(if (selected)
        Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp)) else Modifier)) {
        Panel(content)
        if (selected) Spacer(Modifier.size(1.dp).bringIntoViewRequester(target))
    }
    LaunchedEffect(ui.shownId, id) { if (selected) target.bringIntoView() }
}
@Composable internal fun Feedback(text: String) = Text(text,Modifier.semantics { liveRegion=LiveRegionMode.Assertive },
    color=MaterialTheme.colorScheme.error)
@Composable internal fun Field(label: String,text: String,numeric: Boolean=false,enabled: Boolean=true,onChange:(String)->Unit) =
    OutlinedTextField(text,onChange,Modifier.fillMaxWidth(),enabled=enabled,label={Text(label)},singleLine=numeric,
        keyboardOptions=KeyboardOptions(keyboardType=if(numeric) KeyboardType.Decimal else KeyboardType.Text))
@Composable internal fun FormField(ui: GardenUi,k:String,label:Int,numeric:Boolean=false) =
    Field(stringResource(label),ui.draft.txt(k),numeric,enabled=!ui.saving) { ui.set(k,JsonPrimitive(it)) }
@Composable internal fun Action(label:Int,enabled:Boolean=true,click:()->Unit) = OutlineButton(stringResource(label),click,enabled=enabled)
@Composable internal fun Action(label:String,enabled:Boolean=true,click:()->Unit) = OutlineButton(label,click,enabled=enabled)


/** The reference keeps its mixing view awake. Restore the previous value when this view leaves. */
@Composable internal fun AwakeWhileMixing() {
    val view=androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view) {
        val before=view.keepScreenOn;view.keepScreenOn=true
        onDispose { view.keepScreenOn=before }
    }
}
