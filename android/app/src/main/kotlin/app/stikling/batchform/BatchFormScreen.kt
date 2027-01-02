package app.stikling.batchform

import app.stikling.core.propagations.CuttingProfileField

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.FormSheet
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantFormError
import app.stikling.core.plantform.PlantFormProblem
import app.stikling.core.propagations.BatchFormChecks
import app.stikling.core.propagations.BatchFormData
import app.stikling.core.propagations.BatchFormDraft
import app.stikling.core.propagations.BatchFormRules
import app.stikling.core.propagations.OtherParent
import app.stikling.plantform.*
import app.stikling.plants.ControlShape
import app.stikling.plants.DayField
import app.stikling.plants.DiaryText
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.PickChip
import app.stikling.today.SubjectNames
import kotlin.uuid.Uuid
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonObject

private val drafts = draftSaver<BatchFormDraft>()
private val plantDrafts = draftSaver<PlantFormDraft>()

private val words = FormWords(R.string.batch_form_add, R.string.batch_form_edit, R.string.prop_det_not_found, R.string.batch_form_not_allowed,
    R.string.batch_form_gone, R.string.batch_form_photo_of_new)

/** The parts that are folded away under More details, in their order. */
internal enum class BatchFold(val title: Int, /** The boxes in it, so an error in one of them opens it. */ val fields: Set<String> = emptySet()) {
    Number(R.string.plant_form_number, setOf("collectionNumber")),
    Where(R.string.batch_form_where, setOf("placeId")),
    Arrival(R.string.plant_form_arrival),
    Setup(R.string.batch_form_setup, setOf("waterChangeDays", "driedForHours", "cormSizeMm")),
    About(R.string.batch_form_about),
    Traits(R.string.plant_form_traits),
    Sitter(R.string.plant_form_sitter),
    Swap(R.string.plant_form_swap, setOf("spareCount")),
    Progress(R.string.batch_form_progress, setOf("pottedUpCount", "failedCount", "givenAwayCount", "rootedOn", "seedsGerminated", "firstGerminatedOn", "firstRootOn", "firstLeafOn")),
}

/** The form as it is drawn. [ui] is the part of it that works like a plant's. */
internal class BatchUi(
    val draft: BatchFormDraft, val data: BatchFormData, val ui: FormUi, val text: BatchFormText,
    /** The wish it is for, and how the last one like it was done. */
    val wish: Boolean, val lastTime: JsonObject?,
    val update: ((BatchFormDraft) -> BatchFormDraft) -> Unit,
) {
    val form get() = draft.form
    val shows = draft.shows
}

/** The form for a propagation. [formId] is new each time a form is opened, so one that was saved or left never comes back. */
@Composable
internal fun BatchFormRoute(
    app: StiklingApplication, subject: PlantFormSubject, formId: String, active: ActiveRecords, revision: Long, backLabel: Int,
    leave: () -> Unit, saved: () -> Unit, startAtWater: Boolean = false, milestone: CuttingProfileField? = null,
    /** Opens the form for a plant that already has roots, from the parent when it has one. */
    addPlant: (parentId: String?) -> Unit,
) {
    val language = stringResource(R.string.today_language)
    // Another person, role or collection gets a session of its own, so a save can't end up in the wrong one
    val model: BatchFormViewModel = viewModel(key = "batch-form|$formId|${active.space.id}|${active.hashCode()}|$language",
        factory = viewModelFactory { initializer { BatchFormViewModel(app, subject, formId, active, language) } })
    FormRoute(app, model, formId, drafts, active, revision, leave, saved,
        wish = { draft, state -> state.batch?.let { draft.wish(it, state.dictionary::current)?.key?.id } },
        withoutWish = { it.copy(markWishGot = false) }) { form ->
        val batch = batchForm(form, language)
        FormFrame(form, words, backLabel, if (batch == null) null else ({ save, modifier -> Form(batch, form, save, modifier, addPlant, startAtWater, milestone) }))
    }
}

/** Null until everything it shows has been read. */
@Composable
private fun batchForm(form: FormView<BatchFormDraft>, language: String): BatchUi? {
    val resources = LocalResources.current
    val state = form.state
    val draft = form.draft ?: return null
    val records = state.records ?: return null
    val choices = state.choices ?: return null
    val data = state.batch ?: return null
    val units = choices.settings.units
    val days = remember(resources, language) { DiaryText(resources, language) }
    val text = remember(resources, language, units, days) { BatchFormText(resources, language == "da", units, days) }
    val names = remember(resources) { SubjectNames(resources) }
    val wish = form.offeredWishId != null
    val lastTime = remember(draft, data) { if (draft.isNew) draft.lastTime(data) else null }
    val ui = FormUi(draft.form, PlantFormState(state.today, names = state.names, errors = state.errors, refused = state.refused?.form), records, choices,
        text, names, days) { change -> form.update { it.edit(change) } }
    return BatchUi(draft, data, ui, text, wish, lastTime, form.update)
}

@Composable
private fun Form(batch: BatchUi, form: FormView<BatchFormDraft>, save: (() -> Unit)?, modifier: Modifier, addPlant: (String?) -> Unit, startAtWater: Boolean, milestone: CuttingProfileField?) {
    val ui = batch.ui
    // Decided when the form opens, so nothing moves while it is filled in
    val numberOnTop = rememberSaveable { batch.data.sections.numberOnTop }
    val openSure = rememberSaveable { batch.form.choice("nameQualifier") != null || batch.form.text("nameNote").isNotBlank() }
    val open = rememberFolds { foldsInUse(batch.data) }
    FormBody(form, words, save, modifier, form.state.errors.map { batch.text.problem(it, emptyList()) }.distinct(), reveal = { wrong ->
        open.value += BatchFold.entries.filter { fold -> fold.fields.any { it in wrong } }
    }, edits = BatchFormWords(batch.text, ui, batch.draft.otherParent), first = {
        if (batch.draft.isNew) Hint(stringResource(R.string.batch_form_intro))
        if (startAtWater && batch.shows.waterChange) Group(R.string.batch_water_reminder) { WaterChange(ui) }
        if (milestone != null && batch.shows.firstRootAndLeaf) Group(R.string.batch_form_progress) {
            ProgressDay(batch, milestone.field, if (milestone == CuttingProfileField.Root) R.string.prop_first_root else R.string.prop_first_leaf)
        }
        NameGroup(batch, numberOnTop, openSure)
        batch.lastTime?.let { LastTime(batch, it) }
        HowGroup(batch, addPlant)
        FromGroup(batch)
        PhotosGroup(form, words)
        if (!batch.draft.isNew) Group(R.string.batch_form_about) { About(ui) }
    }) {
        val shown = BatchFold.entries.filter {
            when (it) {
                BatchFold.Number -> !numberOnTop
                BatchFold.Arrival -> batch.shows.arrival
                BatchFold.About -> batch.draft.isNew
                else -> true
            }
        }
        MoreDetails(shown, { it.title }, { batch.text.summary(it, batch.draft, ui) }, open.value, { open.toggle(it) }) { Inside(it, batch, startAtWater, milestone) }
    }
}

/** The parts that open by themselves when a propagation is edited, because there is something in them. */
private fun foldsInUse(data: BatchFormData): Set<BatchFold> = with(data.sections) {
    listOfNotNull(BatchFold.Where.takeIf { locationOpen }, BatchFold.Arrival.takeIf { arrivalOpen }, BatchFold.Setup.takeIf { setupOpen },
        BatchFold.Traits.takeIf { traitsOpen }, BatchFold.Sitter.takeIf { sitterOpen }, BatchFold.Swap.takeIf { swapOpen },
        BatchFold.Progress.takeIf { progressOpen }).toSet()
}

@Composable
private fun NameGroup(batch: BatchUi, numberOnTop: Boolean, openSure: Boolean) {
    val ui = batch.ui
    val hasParent = batch.draft.parentId != null
    var opened by rememberSaveable { mutableStateOf(false) }
    val wrong = ui.error("genus") != null || ui.error("nameQualifier") != null
    val closed = !opened && !wrong && batch.draft.nameCollapsed(batch.data)
    // Typing the parent's name must not close the boxes that are typed in
    if (hasParent && !closed) LaunchedEffect(Unit) { opened = true }
    Group(R.string.plant_form_name) {
        if (closed) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.batch_form_named, ui.names.plant(batch.form.plant).text), style = MaterialTheme.typography.bodyLarge)
            LinkButton(stringResource(R.string.batch_form_change_name), { opened = true })
        } else {
            BotanicalBoxes(ui, R.string.batch_form_genus_example, R.string.batch_form_species_example,
                cultivarExample = null, identify = app.stikling.core.care.SubjectType.Propagation)
            Sureness(ui, openSure)
            PlainBox(ui, "nickname", R.string.plant_form_nickname, R.string.batch_form_nickname_example,
                if (hasParent) R.string.batch_form_name_hint_parent else R.string.plant_form_name_hint)
            if (batch.wish) Tick(stringResource(R.string.batch_form_wish_got), batch.draft.markWishGot) { on -> batch.update { it.copy(markWishGot = on) } }
        }
        if (numberOnTop) Number(ui)
    }
}

@Composable
private fun Number(ui: FormUi) = NumberOnPot(ui, R.string.batch_form_number_example, R.string.batch_form_number_hint, offersNext = false)

@Composable
private fun About(ui: FormUi) = AboutBox(ui, R.string.batch_form_about, R.string.batch_form_about_help)

/** Sits right above the boxes it fills in. */
@Composable
private fun LastTime(batch: BatchUi, last: JsonObject) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
        FlowRow(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
            itemVerticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.batch_form_like_last, batch.text.lastTime(last, batch.data.containerOf(last))),
                Modifier.weight(1f).widthIn(min = 160.dp), style = MaterialTheme.typography.bodyLarge)
            OutlineButton({ batch.update { it.useLastTime(last, batch.data) } }, color = colors.onPrimaryContainer) { Text(stringResource(R.string.batch_form_use)) }
        }
    }
}

@Composable
private fun HowGroup(batch: BatchUi, addPlant: (String?) -> Unit) {
    val ui = batch.ui
    val text = batch.text
    var ready by rememberSaveable { mutableStateOf(false) }
    Group(R.string.batch_form_how) {
        TypeBox(text, batch.form.choice("type"), if (batch.form.choice("type") == "AirLayer") stringResource(R.string.batch_form_explain_air_layer) else null) { type ->
            ui.update { it.pick("type", type) }
        }
        NumberBox(ui, "initialCount", stringResource(R.string.batch_form_how_many), whole = true)
        if (batch.shows.ownRoots) Column {
            Hint(stringResource(R.string.batch_form_own_roots))
            // A parent that is only typed here isn't stored yet
            LinkButton(stringResource(R.string.batch_form_add_as_plant), { addPlant(batch.draft.parentId?.takeIf { id -> ui.choices.plants.any { it.plant.id == id } }) })
        }
        if (batch.shows.readyBy) LinkButton(stringResource(R.string.batch_form_ready_link), { ready = true })
        MediumBox(text, batch.form.choice("medium"), text.mediumHelp(batch.form.medium)) { medium -> ui.update { it.pick("medium", medium) } }
        if (batch.shows.mix) Mix(ui)
        val started = batch.form.day("startedOn") ?: ui.today
        DayField(stringResource(R.string.batch_form_started_on), ui.days.picked(started, ui.today), started, ui.today, ui.today) { day ->
            ui.update { it.date("startedOn", day) }
        }
        if (batch.form.dayFromPhotos != null && batch.form.choice("startedOn") == batch.form.dayFromPhotos) {
            Hint(stringResource(R.string.batch_form_from_photos))
            LinkButton(stringResource(R.string.plant_form_when_use_today), { batch.update { it.keepToday(ui.today) } })
        }
    }
    if (ready) ReadyBySheet(batch) { ready = false }
}

@Composable
private fun TypeBox(text: BatchFormText, picked: String?, help: String? = null, pick: (String) -> Unit) =
    Dropdown(stringResource(R.string.batch_form_type), picked, BatchFormRules.types.map { it to text.type(it) }, help = help) { if (it != null) pick(it) }

@Composable
private fun MediumBox(text: BatchFormText, picked: String?, help: String? = null, pick: (String) -> Unit) =
    Dropdown(stringResource(R.string.plant_form_grows_in), picked, BatchFormRules.media.map { it to text.medium(it) }, help = help) { if (it != null) pick(it) }

/** When it has to be started to be rooted by a day, going by the person's own. Nothing here is stored. */
@Composable
private fun ReadyBySheet(batch: BatchUi, close: () -> Unit) {
    val today = batch.ui.today
    var type by rememberSaveable { mutableStateOf(batch.form.choice("type") ?: "Cutting") }
    var medium by rememberSaveable { mutableStateOf(batch.form.choice("medium") ?: "Water") }
    var by by rememberSaveable { mutableStateOf<String?>(null) }
    FormSheet(close) {
        SheetBody(R.string.batch_form_ready_link) {
            Hint(stringResource(R.string.batch_form_ready_hint))
            TypeBox(batch.text, type) { type = it }
            MediumBox(batch.text, medium) { medium = it }
            val tomorrow = today.plus(1, DateTimeUnit.DAY)
            val day = by?.let(LocalDate::parse)
            key(today) {
                DayField(stringResource(R.string.batch_form_ready_date), day?.let { batch.ui.days.date(it, today) } ?: stringResource(R.string.plant_form_no_day),
                    day?.coerceAtLeast(tomorrow) ?: tomorrow, today, latest = null, earliest = tomorrow) { by = it.toString() }
            }
            if (day != null) LinkButton(stringResource(R.string.numbers_clear_date), { by = null })
            val answer = remember(batch.data, type, medium, by, today) { BatchFormChecks.readyBy(type, medium, by, today, batch.data.propagations) }
            Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (line in answer?.let { batch.text.readyBy(it, type, medium, today) }.orEmpty()) Text(line, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun SheetBody(title: Int, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        content()
    }

@Composable
private fun FromGroup(batch: BatchUi) {
    val ui = batch.ui
    var adding by rememberSaveable { mutableStateOf(false) }
    // A new cutting is seldom bought, so the sellers wait behind a line
    var seller by rememberSaveable { mutableStateOf(batch.data.sections.sellerOpen) }
    Group(R.string.plant_form_from) {
        ParentPicker(ui, stringResource(R.string.batch_form_taken_from), stringResource(R.string.batch_form_no_parent),
            batch.draft.otherParent?.let { Triple(it.id, it.name, it.livesWith) }) { id -> batch.update { it.pickParent(id, batch.data, ui.records.places) } }
        LinkButton(stringResource(R.string.batch_form_parent_not_mine), { adding = true })
        if (batch.shows.seller) {
            if (seller) SellerBox(ui, R.string.batch_form_seller_example)
            else LinkButton(stringResource(R.string.batch_form_bought), { seller = true })
        }
    }
    if (adding) ParentSheet(ui, { adding = false }) { parent ->
        batch.update { it.addParent(parent, batch.data, ui.records.places) }
        adding = false
    }
}

/** A parent that lives with someone else: `ParentNotMine`. It is saved with the propagation. */
@Composable
private fun ParentSheet(ui: FormUi, close: () -> Unit, add: (OtherParent) -> Unit) {
    var typed by rememberSaveable(stateSaver = plantDrafts) {
        mutableStateOf<PlantFormDraft?>(PlantFormDraft(Uuid.random().toString(), true, JsonObject(emptyMap()), JsonObject(emptyMap())))
    }
    var refused by rememberSaveable(stateSaver = plantDrafts) { mutableStateOf<PlantFormDraft?>(null) }
    val draft = typed ?: return
    val missing = listOf(PlantFormError(PlantFormProblem.NameNeeded, "genus"))
    val form = FormUi(draft, PlantFormState(ui.today, names = ui.suggester, errors = missing, refused = refused), ui.records, ui.choices, ui.text, ui.names, ui.days) { change ->
        typed = typed?.let(change)
    }
    FormSheet(close, changed = draft.changed) {
        SheetBody(R.string.batch_form_parent_sheet) {
            Hint(stringResource(R.string.batch_form_parent_sheet_text))
            BotanicalBoxes(form)
            PlainBox(form, "nickname", R.string.plant_form_nickname, R.string.batch_form_parent_example, R.string.plant_form_name_hint)
            PlainBox(form, "livesWith", R.string.plant_form_whose, R.string.plant_form_whose_example)
            Button({
                val parent = OtherParent.of(draft.id, draft.text("genus"), draft.text("species"), draft.text("cultivar"), draft.text("nickname"), draft.text("livesWith"))
                if (parent == null) refused = draft else add(parent)
            }, Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = ControlShape) { Text(stringResource(R.string.plant_form_tag_add)) }
        }
    }
}

@Composable
private fun ColumnScope.Inside(fold: BatchFold, batch: BatchUi, startAtWater: Boolean, milestone: CuttingProfileField?) {
    val ui = batch.ui
    when (fold) {
        BatchFold.Number -> Number(ui)
        BatchFold.Where -> PlacePicker(ui)
        BatchFold.Arrival -> Arrival(ui)
        BatchFold.Setup -> Setup(batch, startAtWater)
        BatchFold.About -> About(ui)
        BatchFold.Traits -> Words(ui, "traits", ui.choices.traits, R.string.plant_form_traits_hint, keepTyping = true)
        BatchFold.Sitter -> SitterBox(ui)
        BatchFold.Swap -> NumberBox(ui, "spareCount", stringResource(R.string.batch_form_spare), help = stringResource(R.string.batch_form_spare_hint), whole = true)
        BatchFold.Progress -> Progress(batch, milestone)
    }
}

@Composable
private fun WaterChange(ui: FormUi) = NumberBox(ui, "waterChangeDays", stringResource(R.string.batch_form_water_change),
    help = stringResource(R.string.batch_form_water_change_hint), whole = true)

/** The existing containers and how many are still free. Typing a name does not create one. */
@Composable
private fun CuttingContainerPicker(batch: BatchUi) {
    val typed = batch.draft.container.orEmpty()
    val use = batch.data.containerUse(typed)
    val clean = batch.data.cleanContainerName(typed)
    val hint = when {
        use == null -> clean?.let { stringResource(R.string.batch_form_container_new, it) }
        use.owned <= 0 -> null
        use.inUse == 0 -> if (use.owned == 1) stringResource(R.string.pots_use_free) else stringResource(R.string.pots_use_all_free, use.owned)
        use.free == 0 -> if (use.owned == 1) stringResource(R.string.pots_use_in_use) else stringResource(R.string.pots_use_all_in_use, use.owned)
        else -> stringResource(R.string.pots_use_some, use.inUse, use.owned, use.free)
    }
    fun pick(value: String) = batch.update { it.copy(container = value) }
    TextBox(typed, ::pick, stringResource(R.string.prop_container), example = stringResource(R.string.batch_form_container_example),
        correct = false, help = hint)
    val choices = batch.data.matchingContainers(typed)
    if (choices.isNotEmpty()) {
        val label = stringResource(R.string.batch_form_containers)
        FlowRow(Modifier.semantics { contentDescription = label }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (name in choices) PickChip(name, false, { pick(name) })
        }
    }
}

@Composable
private fun Setup(batch: BatchUi, startAtWater: Boolean) {
    val ui = batch.ui
    val draft = batch.draft
    if (batch.shows.waterChange && !startAtWater) WaterChange(ui)
    CuttingContainerPicker(batch)
    ChipLabel(stringResource(R.string.batch_form_aids))
    Chips {
        for (aid in BatchFormRules.rootingAids) PickChip(batch.text.aid(aid), aid in batch.form.names("rootingAids"), { ui.update { it.toggle("rootingAids", aid) } })
    }
    Hint(stringResource(R.string.batch_form_aids_hint))
    Tick(stringResource(R.string.batch_form_dry_first), draft.dryFirst) { on -> batch.update { it.dry(first = on) } }
    if (draft.dryFirst) {
        TextBox(draft.dryAmount, { typed -> batch.update { it.dry(amount = typed) } }, stringResource(R.string.batch_form_dry_how_long),
            error = if (draft.dryWrong) stringResource(R.string.batch_form_err_dry) else null, keyboard = KeyboardType.Number)
        Chips {
            PickChip(stringResource(R.string.batch_form_dry_hours), !draft.dryInDays, { batch.update { it.dry(inDays = false) } })
            PickChip(stringResource(R.string.batch_form_dry_days), draft.dryInDays, { batch.update { it.dry(inDays = true) } })
        }
    }
    if (batch.shows.corm) WithInfo(R.string.batch_form_corm_topic, R.string.batch_form_corm_hint, ui.error("cormSizeMm"), onEdge = true) {
        NumberBox(ui, "cormSizeMm", stringResource(R.string.batch_form_corm_size, batch.text.smallUnit), showsError = false)
    }
    NameBox(batch.form.text("experiment"), { typed -> ui.update { it.write("experiment", typed) } }, stringResource(R.string.batch_form_experiment),
        stringResource(R.string.batch_form_experiment_example), batch.data.experiments, stringResource(R.string.batch_form_experiments),
        help = stringResource(R.string.batch_form_experiment_hint))
}

@Composable
private fun Progress(batch: BatchUi, milestone: CuttingProfileField?) {
    val ui = batch.ui
    val shows = batch.shows
    val seed = batch.form.choice("type") == "Seed"
    val stage = batch.form.choice("stage") ?: "Started"
    val label = stringResource(R.string.act_how_far)
    // Done and Failed follow from the counts, so they are only shown
    if (shows.stageEnabled) Dropdown(label, stage, shows.stages.map { it to batch.text.stage(it, seed) }) { picked -> if (picked != null) ui.update { it.pick("stage", picked) } }
    else {
        Text(stringResource(R.string.prop_pair, label, batch.text.stage(stage, seed)), style = MaterialTheme.typography.bodyLarge)
        Hint(stringResource(R.string.batch_form_stage_done))
    }
    if (shows.counts) {
        NumberBox(ui, "pottedUpCount", stringResource(R.string.prop_tl_kind_potted_up), whole = true)
        if (shows.givenAway) NumberBox(ui, "givenAwayCount", stringResource(R.string.prop_tl_kind_gave_away), whole = true)
        NumberBox(ui, "failedCount", stringResource(R.string.prop_stage_failed), whole = true)
        Hint(listOfNotNull(stringResource(R.string.batch_form_correct_counts), if (batch.data.made > 0) stringResource(R.string.batch_form_correct_plants) else null).joinToString(" "))
    }
    if (shows.rootedOn) {
        ProgressDay(batch, "rootedOn", R.string.act_rooted_on)
        Hint(stringResource(R.string.batch_form_rooted_hint))
    }
    if (shows.seeds) {
        NumberBox(ui, "seedsGerminated", stringResource(R.string.batch_form_came_up), help = stringResource(R.string.batch_form_seeds_hint), whole = true)
        ProgressDay(batch, "firstGerminatedOn", R.string.batch_form_first_up)
    }
    if (shows.firstRootAndLeaf) {
        if (milestone != CuttingProfileField.Root) ProgressDay(batch, "firstRootOn", R.string.prop_first_root)
        if (milestone != CuttingProfileField.Leaf) ProgressDay(batch, "firstLeafOn", R.string.prop_first_leaf)
    }
}

/** A day between the start and today, which can be left out. */
@Composable
private fun ProgressDay(batch: BatchUi, key: String, name: Int) {
    val ui = batch.ui
    val label = stringResource(name)
    val day = batch.form.day(key)
    DayField(label, day?.let { ui.days.picked(it, ui.today) } ?: stringResource(R.string.plant_form_no_day), day ?: ui.today, ui.today, ui.today,
        earliest = batch.form.day("startedOn")) { picked -> ui.update { it.date(key, picked) } }
    val error = ui.error(key)
    if (error != null) Below(error, null)
    if (day != null) {
        val clear = stringResource(R.string.batch_form_clear_what, label)
        LinkButton(stringResource(R.string.plant_form_clear), { ui.update { it.date(key, null) } }, Modifier.semantics { contentDescription = clear })
    }
}
