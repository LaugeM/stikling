package app.stikling.problems

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.plants.OpenPages
import app.stikling.core.problems.CaseRead
import app.stikling.core.problems.ProblemBook
import app.stikling.core.problems.ProblemRead
import kotlinx.datetime.daysUntil

/** The pages of this part of the app, written as "kind:id". */
internal object Pages {
    const val LIST = "list"
    const val NEW_CASE = "new"

    fun case(id: String) = "case:$id"
    fun problem(id: String) = "problem:$id"
    fun report(plantId: String) = "report:$plantId"
    fun plant(id: String) = "plant:$id"
}

/** What a page or a form can do: move, and ask for a write. */
internal class ProblemNav(
    val page: String,
    val ui: ProblemsUi,
    val words: ProblemWords,
    val open: (String) -> Unit,
    val back: () -> Unit,
    /** Null where the plant's page can't be shown. */
    val openPlant: ((String) -> Unit)?,
    private val write: (After, suspend ProblemsSession.() -> Any?) -> Unit,
) {
    /** A write from this page. The screen moves on only when it is saved. */
    fun save(after: After = After.Back, block: suspend ProblemsSession.() -> Any?) = write(after, block)

    val enabled get() = !ui.busy
    val canEdit get() = ui.canEdit
}

/** The pests and problems of the collection. [target] is the page it was opened on, empty for the list. */
@Composable
internal fun ProblemsRoute(target: String, active: ActiveRecords, collection: CollectionView, onClose: () -> Unit) {
    val model: ProblemsViewModel = viewModel(
        key = "problems-${active.space.id}-${active.hashCode()}", factory = ProblemsViewModel.factory(active),
    )
    LaunchedEffect(model, collection) { model.load() }
    val app = LocalContext.current.applicationContext as StiklingApplication
    ProblemsScreen(target, model, onClose) { plantId, close ->
        // The plant's page and the pages it leads to, as the Plants tab shows them
        var pages by rememberSaveable { mutableStateOf(listOf("plant:$plantId")) }
        OpenPages(app, collection, pages, R.string.back) { if (it.isEmpty()) close() else pages = it }
    }
}

@Composable
internal fun ProblemsScreen(
    target: String, model: ProblemsViewModel, onClose: () -> Unit, modifier: Modifier = Modifier,
    /** The plant's page, for the links to it. It has a scroll and a way back of its own. */
    plantPage: (@Composable (plantId: String, close: () -> Unit) -> Unit)? = null,
) {
    val ui by model.state.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val words = remember(resources) { ProblemWords(resources) }
    // The open pages, the one shown last. Kept as text so it survives the phone being turned.
    var path by rememberSaveable(target) { mutableStateOf(target.ifEmpty { Pages.LIST }) }
    val page = path.substringAfterLast('\n')
    val holder = rememberSaveableStateHolder()

    fun back() {
        model.clearFailure()
        holder.removeState(page)
        if ('\n' in path) path = path.substringBeforeLast('\n') else onClose()
    }
    fun open(next: String) {
        model.clearFailure()
        path = "$path\n$next"
    }

    LaunchedEffect(ui.after, page) {
        val (from, after) = ui.after ?: return@LaunchedEffect
        if (from == page) {
            when (after) {
                After.Stay -> Unit
                After.Back -> back()
                // The form gives way to the page of what it made
                is After.Open -> {
                    holder.removeState(page)
                    // A form for a new problem that led here is done with too, so Back doesn't return to it
                    path = (path.split('\n').dropLast(1).filterNot { it.startsWith("report:") } + after.page).joinToString("\n")
                }
            }
            model.done()
        }
    }
    // Leaving while a write runs could drop what is typed if it fails
    BackHandler { if (!ui.busy) back() }

    val openPlant: ((String) -> Unit)? = plantPage?.let { { id -> open(Pages.plant(id)) } }
    val nav = ProblemNav(page, ui, words, ::open, { if (!ui.busy) back() }, openPlant) { after, block ->
        model.write(page, after, block)
    }
    holder.SaveableStateProvider(page) {
        if (plantPage != null && page.startsWith("plant:")) {
            val report: (String) -> Unit = { open(Pages.report(it)) }
            CompositionLocalProvider(LocalReportProblem provides report.takeIf { ui.canEdit }, LocalOpenProblem provides ::open) {
                plantPage(page.substringAfter(':'), nav.back)
            }
        } else Page(modifier) {
            val book = ui.book
            // The page waits for a finger that is on Back when it is ready, or the button would be swapped and the tap lost
            val waitingBack = remember { MutableInteractionSource() }
            val backHeld by waitingBack.collectIsPressedAsState()
            when {
                book != null && !backHeld -> Content(nav, book)
                else -> {
                    BackButton(stringResource(R.string.back), nav.back, waitingBack)
                    if (ui.loadFailed) {
                        ErrorLine(stringResource(R.string.problems_app_read_failed))
                        SecondaryButton(stringResource(R.string.rooms_try_again), true, model::load)
                    } else {
                        CircularProgressIndicator()
                    }
                }
            }
        }
    }
}

@Composable
private fun Content(nav: ProblemNav, book: ProblemBook) {
    val kind = nav.page.substringBefore(':')
    val id = nav.page.substringAfter(':', "")
    val case = book.cases.firstOrNull { it.id == id }
    val problem = book.problems.firstOrNull { it.id == id }
    BackButton(stringResource(R.string.back), nav.back)
    when (kind) {
        Pages.LIST -> ListPage(nav, book)
        Pages.NEW_CASE -> CaseFormPage(nav, book, null, plantId = id)
        "report" -> ReportPage(nav, book, id)
        "problem" -> if (problem == null) Muted(stringResource(R.string.problems_problem_gone)) else ProblemPage(nav, book, problem)
        "update", "close" -> when {
            problem == null -> Muted(stringResource(R.string.problems_problem_gone))
            kind == "update" -> UpdatePage(nav, book, problem)
            else -> ClosePage(nav, book, problem)
        }
        else -> if (case == null) {
            Muted(stringResource(R.string.problems_case_gone))
        } else when (kind) {
            "case" -> CasePage(nav, book, case)
            "treat" -> TreatPage(nav, book, case, onStep = false)
            "step" -> TreatPage(nav, book, case, onStep = true)
            "trap" -> TrapPage(nav, book, case)
            "follow" -> FollowPage(nav, book, case)
            "move" -> MovePage(nav, book, case)
            "found" -> FoundPage(nav, book, case)
            else -> CaseFormPage(nav, book, case)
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
    if (book.cases.isEmpty() && problems.isEmpty()) {
        Muted(words.text(R.string.problems_pests_empty))
        if (nav.canEdit) {
            PrimaryButton(words.text(R.string.problems_open_acase), nav.enabled, { nav.open(Pages.NEW_CASE) })
        }
        return
    }
    if (nav.canEdit) {
        PrimaryButton(words.text(R.string.problems_open_pest_case), nav.enabled, { nav.open(Pages.NEW_CASE) })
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
