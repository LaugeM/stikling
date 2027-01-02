package app.stikling.treatments

import app.stikling.LocalMenuLabel
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import app.stikling.edits.SheetCopy
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.*
import app.stikling.R
import app.stikling.core.edits.EditQuestion
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.edits.FormQuestion
import app.stikling.edits.NewerVersion
import androidx.compose.ui.platform.LocalResources
import app.stikling.core.problems.*
import app.stikling.core.today.Mentions
import app.stikling.mentions.MentionField
import app.stikling.mentions.WithNoteLinks
import app.stikling.mentions.rememberMentionSource
import app.stikling.CollectionView
import app.stikling.core.storage.RawRecord
import app.stikling.plantform.GuardForm
import app.stikling.problems.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

@Composable
internal fun TreatmentRoute(active: ActiveRecords, revision: Long, path: String, close: () -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val language = stringResource(R.string.today_language)
    var session by remember(active, language) { mutableStateOf<TreatmentSession?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(active, language, retry) {
        try {
            val store = app.records.open()
            check(app.sync.state.value.active == active)
            session = TreatmentSession(store, active, language, { app.sync.state.value.active == active }, { app.sync.localWrite(active) })
            failed = false
        } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
    }
    // The notes of a checklist can name plants, cuttings and pots, which open their own pages from them
    val mentions = rememberMentionSource(app, CollectionView(active.space, revision), "")
    RecordsPage(active) {
        WithNoteLinks(mentions, emptyList(), pots = false, open = {}) {
            session?.let { TreatmentScreen(it, path, revision, close) } ?: Page {
                BackButton(stringResource(R.string.back), close)
                if (failed) ReadError { retry++ } else CircularProgressIndicator()
            }
        }
    }
}

@Composable
private fun ReadError(retry: () -> Unit) {
    ErrorLine(stringResource(R.string.problems_app_read_failed))
    SecondaryButton(stringResource(R.string.rooms_try_again), true, retry)
}

@Composable
internal fun TreatmentScreen(session: TreatmentSession, path: String, revision: Long, close: () -> Unit) = key(path) {
    val catalogue = path == "plans"
    var attempt by remember { mutableIntStateOf(0) }
    var plans by remember { mutableStateOf<TreatmentPlanPage?>(null) }
    var checklist by remember { mutableStateOf<TreatmentChecklistPage?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var refreshing by rememberSaveable { mutableStateOf(false) }
    var readError by remember { mutableStateOf(false) }
    // Keep large original records and drafts out of the activity's shared saved state buffer.
    val root = LocalContext.current.noBackupFilesDir
    val token = rememberSaveable { treatmentId() }
    val copy = remember(token) { SheetCopy(SheetCopy.folder(root, session.owner.person), token) }
    fun draft(part: String) = Saver<String?, String>(
        save = { text -> text?.let { copy.saveText(part, it) } },
        restore = { copy.readText(part, it) },
    )
    var planForm by rememberSaveable(stateSaver = draft("draft")) { mutableStateOf<String?>(null) }
    var cleanForm by rememberSaveable(stateSaver = draft("before")) { mutableStateOf<String?>(null) }
    var roundForm by rememberSaveable(stateSaver = draft("changes")) { mutableStateOf<String?>(null) }
    var knownId by rememberSaveable { mutableStateOf(path.split(':').getOrNull(2)) }
    val draftId = rememberSaveable { treatmentId() }
    val caseId = path.substringAfter(':', "").substringBefore(':')
    var asking by rememberSaveable { mutableStateOf(false) }
    val model = viewModel<TreatmentWrites>(key = "treatments|$catalogue")
    val writes = remember(model, token) { model.page(token) }
    val question = writes.question
    val busy = writes.busy
    val saveError = writes.failed
    val planBox = remember(planForm) { planForm?.let { Json.decodeFromString<PlanBox>(it) } }
    val roundBox = remember(roundForm) { roundForm?.let { Json.decodeFromString<RoundBox>(it) } }
    fun setPlan(box: PlanBox?) { planForm = box?.let { Json.encodeToString(it) } }
    fun setRound(box: RoundBox?) { roundForm = box?.let { Json.encodeToString(it) } }
    fun open(row: TreatmentPlanEntry?) { setPlan(PlanBox.start(row)); cleanForm = planForm; writes.failed = false }
    fun dropPlan() { question.clear(); planForm = null; cleanForm = null; writes.failed = false }
    val dirty = if (catalogue) planForm != cleanForm else roundBox?.dirty == true
    val leave = { if (!busy) { if (dirty) asking = true else if (planBox != null) dropPlan() else close() } }
    BackHandler { leave() }
    GuardForm(if (catalogue) "treatment|$path" else problemFormId(path), session.owner.space.id, null, dirty || busy, false,
        leave = { if (planBox != null) dropPlan() else { setRound(null); close() } }, saving = busy)
    if (asking) LeaveDialog(stay = { asking = false }) {
        asking = false
        if (planBox != null) dropPlan() else close()
    }
    LaunchedEffect(session, if (catalogue) revision else 0L, attempt) {
        try {
            if (catalogue) {
                plans = withContext(Dispatchers.IO) { session.plans() }
            } else {
                val previous = roundBox?.takeIf { it.dirty || writes.pendingTick != null }?.original
                val page = withContext(Dispatchers.IO) { session.round(caseId, knownId, draftId, previous) }
                checklist = page
                if (page != null) {
                    if (page.entry.original != null) knownId = page.entry.id
                    if (roundBox == null || refreshing || (!dirty && writes.pendingTick == null && page.entry.original != null)) setRound(RoundBox.from(page))
                    refreshing = false
                }
            }
            readError = false
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
            plans = null; checklist = null; readError = true
        } finally { loaded = true }
    }
    LaunchedEffect(writes.saved) {
        val saved = writes.saved ?: return@LaunchedEffect
        writes.saved = null
        if (catalogue) {
            dropPlan()
            attempt++
        } else if (saved.exit) close()
        else {
            if (saved.id != null) knownId = saved.id
            refreshing = true
            attempt++
        }
    }

    fun persist(box: RoundBox, tick: TickChange?, exit: Boolean = false) {
        if (checklist == null || writes.busy || refreshing) return
        val opened = TreatmentRoundEntry(caseId, box.id, box.original?.let { RawRecord.read(session.owner.space, "pestTreatments", it) }, box.base)
        val desired = tick ?: writes.pendingTick
        val answers = question.answers
        writes.save(desired, exit) {
            session.changeRound(opened, box.recipeChanged, box.pick, box.what, box.noteChanged, box.notes, desired,
                box.displayedRecipe?.choice(), answers, box.picked.takeIf { box.pickChanged })
        }
    }

    Page {
        BackButton(stringResource(if (catalogue) LocalMenuLabel.current else R.string.treatment_plans_tick_back_to_case), leave)
        if (saveError && planBox == null) ErrorLine(stringResource(R.string.problems_app_save_failed))
        when {
            readError -> ReadError { attempt++ }
            !loaded -> CircularProgressIndicator()
            catalogue -> plans?.let { PlansBody(it, !busy, ::open) }
            checklist == null -> Muted(stringResource(R.string.treatment_plans_tick_gone))
            roundBox != null -> RoundBody(checkNotNull(checklist), roundBox, !busy && !refreshing, question, close, { updated ->
                if (!busy && !refreshing) setRound(updated)
            }, { updated, tick -> persist(updated, tick) }, {
                if (roundBox.dirty && checklist?.entry?.original != null) persist(roundBox, null, true)
                else leave()
            })
        }
    }
    if (catalogue && planBox != null && session.owner.canEdit) {
        FormSheet(close = ::dropPlan, changed = dirty, saving = busy) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PlanForm(planBox, plans?.recipes.orEmpty(), busy, saveError, ::setPlan, leave, question, ::dropPlan,
                    onSave = { writes.save { session.savePlan(planBox.id, planBox.original, planBox.draft(), question.answers); null } },
                    onDelete = { writes.save { session.deletePlan(planBox.id, checkNotNull(planBox.original)); null } })
            }
        }
    }
}

@Composable
private fun PlansBody(page: TreatmentPlanPage, enabled: Boolean, edit: (TreatmentPlanEntry?) -> Unit) {
    Title(stringResource(R.string.treatment_plans_plans_title))
    if (page.plans.isNotEmpty()) Muted(stringResource(R.string.treatment_plans_plans_intro))
    if (page.canEdit) PrimaryButton(stringResource(R.string.treatment_plans_plans_add_a_plan), enabled, { edit(null) })
    if (page.plans.isEmpty()) {
        Body(stringResource(R.string.treatment_plans_plans_none))
        Muted(stringResource(R.string.treatment_plans_plans_none_hint))
    } else Heading(stringResource(R.string.treatment_plans_plans_your_plans))
    for (p in page.plans) Panel {
        val d = p.draft
        Heading(d.name.orEmpty())
        val summary = d.summary
        if (summary.durationOutOfRange) ErrorLine(stringResource(R.string.treatment_screen_plan_too_long))
        val steps = pluralStringResource(R.plurals.problems_plan_steps, summary.steps, summary.steps.toString())
        val length = summary.days?.let { stringResource(R.string.problems_plan_summary, steps, days(it)) } ?: steps
        Muted(summary.repeats?.let { stringResource(R.string.problems_plan_summary_repeats, length, days(it)) } ?: length)
        d.steps.forEachIndexed { index, s ->
            val what = s.label(page.recipes) ?: stringResource(R.string.problems_case_step)
            Body("${index + 1}. " + if (s.daysAfter > 0) stringResource(R.string.treatment_plans_plans_step_later, what, days(s.daysAfter)) else what)
        }
        d.notes?.takeIf { it.isNotBlank() }?.let { Muted(it) }
        if (page.canEdit) QuietButton(stringResource(R.string.problems_app_edit), enabled, { edit(p) })
    }
}

@Composable
private fun days(count: Int) = pluralStringResource(R.plurals.problems_duration_day, count, count.toString())

@Composable
private fun PlanForm(box: PlanBox, recipes: List<TreatmentPlanChoice>, busy: Boolean, failed: Boolean,
                     change: (PlanBox) -> Unit, cancel: () -> Unit, question: FormQuestion, drop: () -> Unit,
                     onSave: () -> Unit, onDelete: () -> Unit, forCase: Boolean = false) {
    var validate by rememberSaveable(box.id) { mutableStateOf(false) }
    var deleting by rememberSaveable(box.id) { mutableStateOf(false) }
    val enabled = !busy
    fun update(next: PlanBox) { if (enabled) change(next) }
    val errors = box.draft().errors()
    Title(stringResource(if (box.original == null) R.string.treatment_plans_plans_add_a_plan else R.string.treatment_plans_plans_edit_plan))
    if (failed) ErrorLine(stringResource(R.string.problems_app_save_failed))
    if (validate) errors.forEach { issue ->
        ErrorLine(stringResource(when (issue) {
            PlanIssue.NeedsName -> R.string.treatment_plans_plan_needs_name
            PlanIssue.RepeatTooShort -> R.string.treatment_plans_plan_repeat_too_short
            PlanIssue.NeedsStep -> R.string.treatment_plans_plan_needs_step
            PlanIssue.StepsApart -> R.string.treatment_plans_plan_steps_apart
            PlanIssue.NeedsWhat -> R.string.treatment_plans_plan_step_needs_what
            PlanIssue.DurationTooLong -> R.string.treatment_screen_plan_too_long
        }))
    }
    Field(stringResource(R.string.plant_form_name), box.name, { update(box.copy(name = it)) },
        placeholder = stringResource(R.string.treatment_plans_plans_name_placeholder))
    Heading(stringResource(R.string.treatment_plans_plans_steps))
    box.steps.forEachIndexed { i, step -> key(step.id, i) {
        fun replace(next: StepBox) = update(box.copy(steps = box.steps.toMutableList().apply { set(i, next) }))
        Heading("${stringResource(R.string.problems_case_step)} ${i + 1}")
        if (i == 0) Muted(stringResource(R.string.treatment_plans_plans_first_step))
        else Field(stringResource(R.string.treatment_plans_plans_days_after), step.days, { replace(step.copy(days = it)) }, number = true)
        Buttons {
            for ((delta, text) in listOf(-1 to R.string.treatment_plans_plans_move_up, 1 to R.string.treatment_plans_plans_move_down)) {
                QuietButton(stringResource(text, i + 1), enabled && i + delta in box.steps.indices, {
                    val moved = box.steps.toMutableList(); moved.add(i + delta, moved.removeAt(i)); update(box.withSteps(moved))
                })
            }
            QuietButton(stringResource(R.string.treatment_plans_plans_remove_step, i + 1), enabled,
                { update(box.withSteps(box.steps.filterIndexed { k, _ -> i != k })) })
        }
        if (recipes.isNotEmpty()) {
            Label(stringResource(R.string.treatment_plans_plans_recipes_for_step, i + 1))
            Chips(recipes.map { it.id to it.name.orEmpty() }, { it == step.recipe }, { id ->
                val picked = step.step().pick(recipes.first { it.id == id })
                replace(step.copy(recipe = picked.recipeId, what = picked.what.orEmpty()))
            }, enabled)
        }
        Field(stringResource(R.string.ci_what), step.what, {
            replace(step.copy(what = it, recipe = step.step().type(it, recipes).recipeId))
        }, placeholder = stringResource(R.string.treatment_plans_plans_what_placeholder))
        Field(stringResource(R.string.plant_form_arrival_note), step.note, { replace(step.copy(note = it)) },
            placeholder = stringResource(R.string.treatment_plans_plans_note_placeholder))
        HorizontalDivider()
    } }
    SecondaryButton(stringResource(R.string.treatment_plans_plans_add_step), enabled, {
        val s = box.draft().addStep(treatmentId()).steps.last()
        update(box.copy(steps = box.steps + StepBox.from(s)))
    })
    CheckRow(stringResource(R.string.treatment_plans_plans_repeat), box.repeat, {
        update(box.copy(repeat = it, repeatDays = box.draft().repeat(it).repeatAfterDays?.toString().orEmpty()))
    })
    if (box.repeat) Field(stringResource(R.string.treatment_plans_plans_repeat_days), box.repeatDays,
        { update(box.copy(repeatDays = it)) }, number = true)
    Field(stringResource(R.string.ci_notes), box.notes, { update(box.copy(notes = it)) },
        placeholder = stringResource(R.string.treatment_plans_plans_notes_placeholder))
    fun submit() {
        validate = true
        if (errors.isEmpty()) onSave()
    }
    NewerVersion(question, TreatmentWords(ProblemWords(LocalResources.current)), enabled, ::submit, drop)
    PrimaryButton(stringResource(if (forCase) R.string.problems_case_start_plan else if (box.original == null) R.string.treatment_plans_plans_add_plan else R.string.supplies_supplies_save_changes),
        enabled, ::submit)
    QuietButton(stringResource(R.string.cancel), enabled, cancel)
    if (box.original != null) QuietButton(stringResource(R.string.away_delete), enabled, { deleting = true }, true)
    if (deleting) Confirm(stringResource(R.string.treatment_plans_plans_delete_confirm, box.name),
        stringResource(R.string.away_delete), { deleting = false; onDelete() }, { deleting = false })
}

@Composable
private fun RoundBody(page: TreatmentChecklistPage, box: RoundBox, enabled: Boolean, question: FormQuestion, close: () -> Unit, change: (RoundBox) -> Unit,
                      save: (RoundBox, TickChange?) -> Unit, done: () -> Unit) {
    Title(stringResource(if (page.round) R.string.treatment_plans_round_page_title else R.string.treatment_plans_tick_page_title))
    page.step?.let { step ->
        val label = stringResource(R.string.problems_treat_step, page.number.toString(), page.totalSteps.toString(), page.planName.orEmpty())
        // One text block keeps the instruction with its step, including for TalkBack.
        Muted(step.checklistInstruction(label))
    }
    if (page.canEdit) {
        Heading(stringResource(R.string.treatment_plans_round_what))
        val picked = box.displayedRecipe
        if (page.recipes.isNotEmpty()) {
            Label(stringResource(R.string.treatment_plans_treat_recipes))
            Chips(page.recipes.map { it.id to (if (picked != null && it.id == picked.id) picked.name else it.name).orEmpty() } +
                ("" to stringResource(R.string.problems_treat_something_else)),
                { it == (box.pick ?: "") }, { choice ->
                    val id = choice.ifEmpty { null }
                    if (id != box.pick) {
                        val selected = page.recipes.find { it.id == id }
                        val next = box.copy(pick = id, what = "", recipeChanged = true, displayedRecipe = selected?.let(RecipeBox::from))
                        change(next)
                        if (page.entry.original != null) save(next, null)
                    }
                }, enabled)
        }
        if (picked != null) {
            val words = ProblemWords(androidx.compose.ui.platform.LocalResources.current)
            if (picked.ingredients.isNotEmpty()) Muted(picked.ingredients.joinToString(" · ") { ingredient ->
                words.ingredient(ingredient.asIngredient())
            })
            picked.method?.takeIf { it.isNotBlank() }?.let { Muted(it) }
        } else Field(stringResource(R.string.problems_treat_what_used), box.what, {
            if (enabled) {
                val original = (box.base.field("what") as? JsonPrimitive)?.contentOrNull.orEmpty()
                val hadRecipe = (box.base.field("recipeId") as? JsonPrimitive)?.contentOrNull != null
                change(box.copy(what = it, pick = null, recipeChanged = hadRecipe || it != original, displayedRecipe = null))
            }
        }, placeholder = stringResource(R.string.problems_treat_what_placeholder))
        val basePicked = remember(box.base) { Mentions.stored(box.base) }
        MentionField(box.notes, box.picked, R.string.ci_notes, R.string.problems_treat_notes_placeholder, enabled) { text, links ->
            if (enabled) change(box.copy(
                notes = text, noteChanged = text != (box.base.field("notes") as? JsonPrimitive)?.contentOrNull.orEmpty(),
                picked = links, pickChanged = links != basePicked,
            ))
        }
        // With a soft keyboard, an explicit commit is clearer than interpreting each keystroke as a save.
        NewerVersion(question, TreatmentWords(ProblemWords(LocalResources.current)), enabled, { save(box, null) }, close)
        if (question.question != EditQuestion.Deleted && (box.dirty && page.entry.original != null || question.question != null)) {
            SecondaryButton(stringResource(R.string.supplies_supplies_save_changes), enabled, { save(box, null) })
        }
    }
    val (checked, total) = page.progress
    val progress = pluralStringResource(R.plurals.treatment_plans_tick_progress, total, checked, total)
    Muted(progress, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (total > 0) LinearProgressIndicator(progress = { checked.toFloat() / total }, modifier = Modifier.fillMaxWidth())
    PrimaryButton(stringResource(R.string.ci_card_done), enabled, done)
    if (page.groups.isEmpty()) Muted(stringResource(R.string.treatment_plans_tick_no_plants))
    for (group in page.groups) {
        val heading = if (group.foundOn) stringResource(R.string.treatment_plans_tick_found_on)
            else if (group.noRoom) stringResource(R.string.ci_room_no_room) else group.name.orEmpty()
        Panel {
            Heading(heading)
            if (page.showGroupButton(group)) {
                val on = !group.all(page.entry.ticks)
                val label = if (on) stringResource(R.string.treatment_plans_round_tick_all, group.rows.size)
                    else stringResource(R.string.treatment_plans_round_untick_all)
                SecondaryButton("$label · $heading", enabled, { save(box, TickChange(group.rows.map { it.id }, on)) })
            }
            group.rows.forEach { row ->
                val on = row.id in page.entry.ticks.orEmpty()
                if (page.canEdit && enabled)
                    CheckRow(row.label, on, { desired -> save(box, TickChange(listOf(row.id), desired)) })
                else androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .semantics(mergeDescendants = true) {
                        role = Role.Checkbox
                        toggleableState = androidx.compose.ui.state.ToggleableState(on)
                        disabled()
                    }, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(on, onCheckedChange = null, enabled = false)
                    Spacer(Modifier.width(8.dp))
                    Body(row.label)
                }
            }
        }
    }
}

@Composable
internal fun MakePlan(nav: ProblemNav, book: ProblemBook, case: CaseRead) {
    var form by rememberSaveable { mutableStateOf(Json.encodeToString(PlanBox.start())) }
    val box = remember(form) { Json.decodeFromString<PlanBox>(form) }
    var day by rememberSaveable { mutableStateOf(book.today.toString()) }
    WatchForm(nav, form, day)
    val on = kotlinx.datetime.LocalDate.parse(day)
    DateButton(nav.words.text(R.string.problems_case_start_on), on, nav.words.date(on), { day = it.toString() },
        min = case.view.case.startedOn, max = book.today)
    val recipes = book.recipes.map { TreatmentPlanChoice(it.id, it.name, emptyList(), it.method, it.daysBeforeEating) }
    PlanForm(box, recipes, !nav.enabled, false, { form = Json.encodeToString(it) }, nav.back, nav.question, nav.drop,
        onSave = { nav.save(After.CaseNotice(R.string.case_notice_following, leave = true)) { makePlan(case.id, box.id, box.draft(), on) } }, onDelete = {}, forCase = true)
}
