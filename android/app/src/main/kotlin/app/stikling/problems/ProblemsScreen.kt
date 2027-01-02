package app.stikling.problems

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.LocalMenuLabel
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.CatalogueDestination
import app.stikling.LeaveDialog
import app.stikling.R
import app.stikling.core.guides.CareGuide
import app.stikling.guides.CareGuideLink
import app.stikling.treatments.TreatmentRoute
import app.stikling.StiklingApplication
import app.stikling.edits.FormQuestion
import app.stikling.plantform.FormPlace
import app.stikling.plantform.GuardForm
import app.stikling.plantform.GuardFormPlace
import app.stikling.plantform.LocalFormPlace
import app.stikling.plantform.KeepPage
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plants.OpenPages
import app.stikling.plants.plantPageAtEntry
import app.stikling.mentions.MentionSource
import app.stikling.mentions.WithNoteLinks
import app.stikling.mentions.rememberMentionSource
import app.stikling.core.model.ProblemSign
import app.stikling.core.problems.CaseRead
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.problems.ProblemBook
import app.stikling.core.today.CloseOutcome
import app.stikling.core.problems.ProblemRead
import app.stikling.core.care.SubjectType
import kotlin.uuid.Uuid
import kotlinx.datetime.daysUntil

/**
 * The pages of this part of the app, written as "kind:id". A form that takes photos has an id of its own after that, a new
 * one each time it is opened, since photos that were left with one form must not turn up in the next.
 */
internal object Pages {
    const val LIST = "list"
    const val NEW_CASE = "new"

    /** The form for a new case, which can start from a plant. */
    fun newCase(plantId: String = "") = "$NEW_CASE:$plantId:${Uuid.random()}"
    fun case(id: String) = "case:$id"
    /** Keep the step and round the person tapped, even across a refresh or process restart. */
    fun move(caseId: String, stepId: String, round: Int) = "move:$caseId:$stepId:$round"
    fun treat(caseId: String) = "treat:$caseId:${Uuid.random()}"

    /** The same form as [treat], for the step the plan is at. */
    fun step(caseId: String, stepId: String, round: Int) = "step:$caseId:${Uuid.random()}:$stepId:$round"

    fun stepId(page: String) = page.split(':').getOrNull(3)
    fun stepRound(page: String) = page.split(':').getOrNull(4)?.toIntOrNull()
    fun problem(id: String) = "problem:$id"

    /** The question about marking the plant as died, after a problem ended that way. */
    fun died(problemId: String) = "$DIED:$problemId"
    const val DIED = "died"

    /** A page of another part of the collection that a note names, like a propagation or a pot. */
    fun mention(route: String) = "$MENTION:$route"
    fun mentionRoute(page: String) = page.substringAfter("$MENTION:")
    const val MENTION = "mention"
    fun report(plantId: String) = "report:$plantId:${Uuid.random()}"
    fun update(problemId: String) = "update:$problemId:${Uuid.random()}"
    fun editProblem(problemId: String) = "editProblem:$problemId"

    /** Looking a plant over for pests, and which case what was found belongs to. */
    fun checkPlant(plantId: String) = "$CHECK:$plantId"
    fun foundOn(plantId: String) = "$FOUND_ON:$plantId"
    const val CHECK = "checkPlant"
    const val FOUND_ON = "foundOn"

    fun editUpdate(updateId: String) = "editUpdate:$updateId"

    /** The symptom check for the picked [signs], which may not be saved yet. */
    fun symptoms(plantId: String, signs: List<ProblemSign>) = "symptoms:$plantId:${signs.joinToString(",") { it.name }}"

    fun signs(page: String) = page.substringAfterLast(':').split(',').mapNotNull { name -> ProblemSign.entries.firstOrNull { it.name == name } }

    fun id(page: String) = page.substringAfter(':', "").substringBefore(':')

    /** The id of its own that the form on [page] has, for the photos that wait for it. */
    fun form(page: String) = page.takeIf { it.substringBefore(':') in WITH_PHOTOS }?.split(':')?.getOrNull(2)
    fun plant(id: String) = "plant:$id"

    private val WITH_PHOTOS = setOf("report", "update", NEW_CASE, "treat", "step")
}

/** What the screen knows of the form on its page. Null on a page with no form, and while the form isn't drawn. */
internal class OpenForm {
    var changed: Boolean? = null
    var photos = false
}

/** The id the guard knows the form on [page] by. */
internal fun problemFormId(page: String) = Pages.form(page) ?: "problem|$page"

/**
 * Every form of pests and problems calls this with [values], what it would save. It is unsaved when they are no longer
 * what they were as the form opened, and while a save runs. Back and Cancel are [ProblemNav.back], which then asks.
 * [photos] is whether some wait for its Save.
 */
@Composable
internal fun WatchForm(nav: ProblemNav, vararg values: Any?, photos: Boolean = false) {
    val now = values.joinToString("\u0000")
    val opened = rememberSaveable { now }
    // A good save is done with what was typed, though the form is still drawn for a moment
    val changed = (now != opened || photos) && !nav.saved
    SideEffect {
        nav.form.changed = changed
        nav.form.photos = photos
    }
    DisposableEffect(nav.form) { onDispose { nav.form.changed = null } }
    GuardForm(
        problemFormId(nav.page), nav.space, makes = SubjectType.Plant.takeIf { Pages.form(nav.page) != null },
        unsaved = changed || !nav.enabled, photos = photos, leave = nav.drop,
        saving = !nav.enabled,
    )
}

/** What a page or a form can do: move, and ask for a write. */
internal class ProblemNav(
    val page: String,
    val ui: ProblemsUi,
    val words: ProblemWords,
    val open: (String) -> Unit,
    /** Leaves the page. A form with a change asks first, and while it saves nothing happens. */
    val back: () -> Unit,
    /** Null where the plant's page can't be shown. */
    val openPlant: ((String) -> Unit)?,
    /** Opens the plant's page at one of its diary entries. Null where the plant's page can't be shown. */
    val openPlantEntry: ((String, String) -> Unit)? = null,
    val form: OpenForm,
    val question: FormQuestion,
    val space: String,
    val hasTreatmentPages: Boolean,
    val hasRecipePage: Boolean,
    /** Null where photos can't be shown or added. */
    val photos: ProblemPhotos?,
    /** Leaves the page without asking, once the person has said so. */
    val drop: () -> Unit,
    /** The plant as it was when the close form of the problem on this page opened, as JSON. Null when there is none. */
    val openedPlant: String? = null,
    /** Keeps the plant as it was when the close form of the problem on this page opened. */
    val keepOpenedPlant: (String) -> Unit = {},
    private val write: (After, suspend ProblemsSession.() -> Any?) -> Unit,
) {
    /** A write from this page. The screen moves on only when it is saved. */
    fun save(after: After = After.Back, block: suspend ProblemsSession.() -> Any?) = write(after, block)

    val enabled get() = !ui.busy
    val canEdit get() = ui.canEdit
    val saved get() = ui.after?.first == page
}

/** The pests and problems of the collection. [target] is the page it was opened on, empty for the list. */
@Composable
internal fun ProblemsRoute(target: String, active: ActiveRecords, collection: CollectionView, onClose: () -> Unit) {
    val model: ProblemsViewModel = viewModel(
        key = "problems-${active.space.id}-${active.hashCode()}", factory = ProblemsViewModel.factory(active),
    )
    LaunchedEffect(model, collection) { model.load() }
    // A link in a reading page over Search uses Search's guard. Don't forget forms on the covered problem stack.
    if (LocalFormPlace.current != FormPlace.Search) GuardFormPlace(FormPlace.Problems)
    val app = LocalContext.current.applicationContext as StiklingApplication
    // A page another part of the app shows, and the pages it leads to, as the Plants tab shows them
    val show: @Composable (route: String, close: () -> Unit) -> Unit = { route, close ->
        var pages by rememberSaveable(route) { mutableStateOf(listOf(route)) }
        OpenPages(app, collection, pages, R.string.back) { if (it.isEmpty()) close() else pages = it }
    }
    ProblemsScreen(target, model, onClose, space = active.space.id, listBackLabel = LocalMenuLabel.current,
        recipePage = { close -> CatalogueDestination.Recipes.Open(collection, R.string.problems_case_log_treatment, null, close) },
        treatmentPage = { path, close -> TreatmentRoute(active, collection.revision, path, close) },
        photos = remember(app, collection) { ProblemPhotos(app, collection) },
        mentionPage = show,
        mentions = rememberMentionSource(app, collection, ""),
        plantPage = { plantId, close -> show(Pages.plant(plantId), close) },
    )
}

@Composable
internal fun ProblemsScreen(
    target: String, model: ProblemsViewModel, onClose: () -> Unit, modifier: Modifier = Modifier,
    /** The collection's space, for the guard of the forms. */
    space: String = "",
    listBackLabel: Int = R.string.back,
    treatmentPage: (@Composable (page: String, close: () -> Unit) -> Unit)? = null,
    recipePage: (@Composable (close: () -> Unit) -> Unit)? = null,
    photos: ProblemPhotos? = null,
    /** Any other page of the collection that a note names, like a propagation or a pot. */
    mentionPage: (@Composable (route: String, close: () -> Unit) -> Unit)? = null,
    /** Null where the notes of this screen show no links to the records they name. */
    mentions: MentionSource? = null,
    /** The plant's page, for the links to it. It has a scroll and a way back of its own. */
    plantPage: (@Composable (plantId: String, close: () -> Unit) -> Unit)? = null,
) {
    val ui by model.state.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val context = LocalContext.current
    val words = remember(resources) { ProblemWords(resources) }
    // The open pages, the one shown last. Kept as text so it survives the phone being turned.
    var path by rememberSaveable(target) { mutableStateOf(target.ifEmpty { Pages.LIST }) }
    // The plant as it was when the close form opened, and the problem it is for. The question after a close with Died
    // starts from it, and the problem it is for keeps it from ever belonging to another one.
    var closeOpened by rememberSaveable { mutableStateOf("") }
    var closeProblem by rememberSaveable { mutableStateOf("") }
    var caseNotice by rememberSaveable(space, target) { mutableStateOf(0) }
    var noticeFor by rememberSaveable(space, target) { mutableStateOf("") }
    var noticeDetail by rememberSaveable(space, target) { mutableStateOf("") }
    var keptProblem by rememberSaveable(space, target) { mutableStateOf("") }
    var keptOutcome by rememberSaveable(space, target) { mutableStateOf("") }
    val page = path.substringAfterLast('\n')
    // It is kept as long as the close form or its question is open, and the next time the form opens it starts anew
    LaunchedEffect(page) {
        if (page.substringBefore(':') !in setOf("close", Pages.DIED)) {
            closeOpened = ""
            closeProblem = ""
        }
    }
    val holder = rememberSaveableStateHolder()
    val guard = LocalUnsavedForms.current
    val form = remember(page) { OpenForm() }
    var asking by rememberSaveable(page) { mutableStateOf(false) }

    /** Forgets what was typed on pages that are closed for good. A form that wasn't [saved] drops its photos too. */
    fun forget(closed: List<String>, saved: Boolean) = closed.forEach {
        holder.removeState(it)
        guard?.forget(problemFormId(it))
        if (!saved) photos?.drop(it)
    }

    fun back(saved: Boolean = false) {
        caseNotice = 0
        keptProblem = ""
        model.clearFailure()
        model.question.clear()
        asking = false
        forget(listOf(page), saved)
        val under = path.split('\n').dropLast(1)
        // Making a plan from the chooser starts it immediately. Only then is the chooser finished as well.
        val fromChooser = saved && page.startsWith("makePlan:") && under.lastOrNull() == "follow:${Pages.id(page)}"
        if (fromChooser) forget(under.takeLast(1), saved = true)
        val remaining = if (fromChooser) under.dropLast(1) else under
        if (remaining.isNotEmpty()) path = remaining.joinToString("\n") else onClose()
    }
    fun open(next: String) {
        caseNotice = 0
        keptProblem = ""
        model.clearFailure()
        path = "$path\n$next"
    }

    LaunchedEffect(ui.after, page) {
        val (from, after) = ui.after ?: return@LaunchedEffect
        if (from == page) {
            when (after) {
                is After.CaseNotice -> {
                    if (after.leave) back(saved = true)
                    noticeFor = Pages.id(from)
                    noticeDetail = if (after.text == R.string.case_notice_following)
                        ui.book?.cases?.firstOrNull { it.id == noticeFor }?.view?.case?.planName.orEmpty()
                    else after.detail.orEmpty()
                    caseNotice = after.text
                }
                is After.KeptEnding -> {
                    back(saved = true)
                    keptProblem = Pages.id(from)
                    keptOutcome = after.result.outcome?.name.orEmpty()
                }
                After.Stay -> Unit
                is After.NeighbourNotice -> Toast.makeText(context, resources.getString(after.text, after.plant), Toast.LENGTH_LONG).show()
                After.Back -> {
                    // The plant's page says it only in its folded part, so it is said here
                    if (page.startsWith("${Pages.CHECK}:")) Toast.makeText(context, R.string.problems_check_saved, Toast.LENGTH_SHORT).show()
                    if (page.startsWith("${Pages.DIED}:")) Toast.makeText(context, R.string.problems_problem_marked_died, Toast.LENGTH_SHORT).show()
                    back(saved = true)
                }
                is After.TreatIfActive -> {
                    val case = ui.book?.cases?.firstOrNull { it.id == after.caseId }
                    if (case?.view?.case?.status == PestCaseStatus.Active) open(Pages.treat(after.caseId))
                }
                // The form gives way to the page of what it made
                is After.Open -> {
                    // A form for a new problem that led here is done with too, so Back doesn't return to it
                    // and neither is the symptom check that was opened from it, or the look at a plant that found something
                    val below = path.split('\n').dropLast(1)
                    val (reports, under) = below.withIndex().partition { (at, it) ->
                        it.startsWith("report:") || it.startsWith("${Pages.CHECK}:") || it.startsWith("${Pages.FOUND_ON}:") ||
                            it.startsWith("symptoms:") && below.getOrNull(at - 1)?.startsWith("report:") == true
                    }.let { (done, kept) -> done.map { it.value } to kept.map { it.value } }
                    forget(reports, saved = false)
                    forget(listOf(page), saved = true)
                    path = (under + after.page).joinToString("\n")
                }
            }
            model.done()
        }
    }
    // Back, Cancel and the arrow. Leaving while a write runs could drop what is typed if it fails.
    val leave: () -> Unit = {
        if (!ui.busy) {
            // Before the form is drawn again, the guard still knows what was typed in it
            if (form.changed ?: (guard?.knows(problemFormId(page)) == true)) asking = true else back()
        }
    }
    BackHandler { leave() }
    if (asking) LeaveDialog(form.photos || guard?.hasPhotos(problemFormId(page)) == true, stay = { asking = false }) { back() }

    val openPlant: ((String) -> Unit)? = plantPage?.let { { id -> open(Pages.plant(id)) } }
    val openPlantEntry: ((String, String) -> Unit)? = plantPage?.let { { id, entry -> open(plantPageAtEntry(id, entry)) } }
    val nav = ProblemNav(page, ui, words, ::open, leave, openPlant, openPlantEntry, form, model.question, space, hasTreatmentPages = treatmentPage != null, hasRecipePage = recipePage != null, photos = photos, drop = { back() },
        openedPlant = closeOpened.takeIf { it.isNotEmpty() && closeProblem == Pages.id(page) },
        keepOpenedPlant = { stored -> closeProblem = Pages.id(page); closeOpened = stored },
    ) { after, block ->
        model.write(page, after, block)
    }
    // The records the notes of this book name, for the links that work and the names that don't
    val mentionsIn = remember(ui.book) { ui.book?.cases?.flatMap { case -> case.treatments.flatMap { it.mentions } }.orEmpty() }
    WithNoteLinks(mentions, mentionsIn, ui.canEdit, { open(Pages.mention(it)) }) {
        holder.KeepPage(page) {
            if (page == "treatment-recipes" && recipePage != null) {
                recipePage { back() }
            } else if (treatmentPage != null && page.substringBefore(':') in setOf("round", "ticks")) {
                treatmentPage(page) { back() }
            } else if (mentionPage != null && page.startsWith("${Pages.MENTION}:")) {
                mentionPage(Pages.mentionRoute(page)) { back() }
            } else if (plantPage != null && page.startsWith("plant:")) {
                val report: (String) -> Unit = { open(Pages.report(it)) }
                CompositionLocalProvider(LocalReportProblem provides report.takeIf { ui.canEdit }, LocalOpenProblem provides ::open) {
                    plantPage(page.substringAfter(':'), nav.back)
                }
            } else Page(modifier, ready = ui.book != null) {
                val book = ui.book
                // One button for the page and for the wait before it, so a tap that is under way when the page gets ready counts
                BackButton(stringResource(if (page == Pages.LIST) listBackLabel else R.string.back), nav.back)
                val announced = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                if (caseNotice != 0 && page == Pages.case(noticeFor)) Muted(words.text(caseNotice, noticeDetail), announced)
                if (page == Pages.problem(keptProblem)) {
                    CloseOutcome.entries.firstOrNull { it.name == keptOutcome }?.let {
                        Muted(words.text(R.string.case_problem_closed_elsewhere, words.outcome(it)), announced)
                    }
                }
                when {
                    book != null -> Content(nav, book)
                    ui.loadFailed -> {
                        ErrorLine(stringResource(R.string.problems_app_read_failed))
                        SecondaryButton(stringResource(R.string.rooms_try_again), true, model::load)
                    }
                    else -> CircularProgressIndicator()
                }
            }
        }
    }
}

@Composable
private fun Content(nav: ProblemNav, book: ProblemBook) {
    val kind = nav.page.substringBefore(':')
    val id = Pages.id(nav.page)
    val case = book.cases.firstOrNull { it.id == id }
    val problem = book.problems.firstOrNull { it.id == id }
    when (kind) {
        Pages.LIST -> ListPage(nav, book)
        Pages.NEW_CASE -> CaseFormPage(nav, book, null, plantId = id)
        "edit" -> EditCasePage(nav, book, case)
        "report" -> ReportPage(nav, book, id)
        Pages.CHECK -> CheckPlantPage(nav, book, id)
        Pages.FOUND_ON -> FoundOnPage(nav, book, id)
        "problem" -> if (problem == null) Muted(stringResource(R.string.problems_problem_gone)) else ProblemPage(nav, book, problem)
        "editProblem" -> EditProblemPage(nav, book, problem)
        "update" -> UpdatePage(nav, book, problem)
        "symptoms" -> SymptomPage(nav, book, id, Pages.signs(nav.page))
        "editUpdate" -> EditUpdatePage(nav, book, id)
        "close" -> if (problem == null) Muted(stringResource(R.string.problems_problem_gone)) else ClosePage(nav, book, problem)
        Pages.DIED -> if (problem == null) Muted(stringResource(R.string.problems_problem_gone)) else DiedPage(nav, problem)
        else -> if (case == null) {
            Muted(stringResource(R.string.problems_case_gone))
        } else when (kind) {
            "case" -> CasePage(nav, book, case)
            "treat" -> TreatPage(nav, book, case, onStep = false)
            "step" -> TreatPage(nav, book, case, onStep = true)
            "trap" -> TrapPage(nav, book, case)
            "follow" -> FollowPage(nav, book, case)
            "makePlan" -> if (nav.canEdit) app.stikling.treatments.MakePlan(nav, book, case)
            "move" -> MovePage(nav, book, case)
            else -> FoundPage(nav, book, case)
        }
    }
    if (nav.ui.saveFailed) ErrorLine(stringResource(R.string.problems_app_save_failed))
}

/** Pests.razor: the cases that are due, the open ones, the open problems and the resolved cases. */
@Composable
private fun ListPage(nav: ProblemNav, book: ProblemBook) {
    val words = nav.words
    val open = book.cases.filter { it.view.case.isOpen }
    val due = open.filter { it.view.isDue }.sortedBy { it.view.daysUntilDue }
    val waiting = open.filterNot { it.view.isDue }
    val resolved = book.cases.filterNot { it.view.case.isOpen }
    val problems = book.problems.filter { it.isOpen && it.plant?.inCollection == true }

    Title(words.text(R.string.problems_pests_title))
    if (open.isNotEmpty()) Muted(words.plural(R.plurals.problems_open_case, open.size))
    CareGuideLink(CareGuide.CheckingForPests, words.text(R.string.problems_pests_title))
    app.stikling.guides.ReadGuidesAhead()
    if (book.cases.isEmpty() && problems.isEmpty()) {
        Muted(words.text(R.string.problems_pests_empty))
        if (nav.canEdit) {
            PrimaryButton(words.text(R.string.problems_open_acase), nav.enabled, { nav.open(Pages.newCase()) })
        }
        return
    }
    if (nav.canEdit) {
        PrimaryButton(words.text(R.string.problems_open_pest_case), nav.enabled, { nav.open(Pages.newCase()) })
    }
    if (due.isNotEmpty()) {
        Heading("${words.text(R.string.problems_pests_due_now)} (${due.size})")
        due.forEach { CaseRow(nav, it) }
    }
    if (waiting.isNotEmpty()) {
        Heading("${words.text(R.string.problems_pests_open)} (${waiting.size})")
        waiting.forEach { CaseRow(nav, it) }
    }
    if (problems.isNotEmpty()) {
        Heading("${words.text(R.string.problems_pests_problems)} (${problems.size})")
        problems.forEach { ProblemRow(nav, book, it) }
    }
    if (resolved.isNotEmpty()) {
        Heading("${words.text(R.string.problems_pests_resolved)} (${resolved.size})")
        resolved.forEach { CaseRow(nav, it) }
    }
}

@Composable
private fun CaseRow(nav: ProblemNav, row: CaseRead) {
    val words = nav.words
    val view = row.view
    val case = view.case
    OpenRow(words.pest(case.pest), { nav.open(Pages.case(row.id)) }, R.drawable.ic_pest, alertTile = case.isOpen) {
        // "In treatment" next to "no treatment yet" would contradict itself, so it waits for the first treatment
        val untreated = case.isOpen && !view.isCheck && view.last == null
        if (case.isOpen && !untreated) Badge(words.status(case.status))
        Muted(
            words.joined(
                words.scopeAndCount(view),
                view.cleanDays?.let { words.text(R.string.problems_pests_clean_days, it.toString(), view.cleanTarget.toString()) },
            ),
        )
        val found = words.date(case.startedOn)
        val resolvedOn = row.resolvedOn
        if (view.daysUntilDue != null) {
            val due = words.joined(words.due(view), words.text(R.string.problems_pests_found_due, found))
            if (view.isDue) Alert(due) else Muted(due)
        } else {
            Muted(
                when {
                    view.planDoneOn != null && case.isOpen -> words.text(R.string.problems_pests_plan_done_found, found)
                    resolvedOn != null -> words.text(R.string.problems_pests_resolved_on, words.date(resolvedOn))
                    else -> words.text(R.string.problems_pests_found, found)
                },
            )
        }
    }
}

/** "Yellow leaves · 9 days · worse": only what happened, never what to do. */
@Composable
private fun ProblemRow(nav: ProblemNav, book: ProblemBook, row: ProblemRead) {
    val words = nav.words
    val plant = row.plant ?: return
    val name = words.name(plant)
    OpenRow(
        name.text, { nav.open(Pages.problem(row.id)) }, R.drawable.ic_plants, alertTile = false, italic = name.italic,
    ) {
        Muted(
            words.joined(
                words.signs(row.problem.knownSigns),
                words.duration(maxOf(0, row.problem.startedOn.daysUntil(book.today))),
                row.updates.firstNotNullOfOrNull { words.trend(it.trend) }?.lowercase(),
            ),
        )
    }
}
