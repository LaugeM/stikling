package app.stikling.promises

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.CollectionView
import app.stikling.StiklingApplication
import app.stikling.core.model.PromiseOf
import app.stikling.core.promises.PromiseCard
import app.stikling.core.promises.PromiseCardRow

/**
 * What one subject's card and its sheets share. A page keeps it outside its list and draws the sheets
 * there, so a sheet and what is typed in it stay when the card scrolls away, is hidden or moves to the
 * other column as the phone is turned.
 */
internal class Promises(
    val of: PromiseOf, val subjectId: String, val asksCount: Boolean, val showWhenEmpty: Boolean,
    /** Null until there is a collection to read. */
    val model: PromisesViewModel?,
    val view: CollectionView,
    /** The open sheet: "new", "edit", "handover" or "delete". */
    val sheet: MutableState<String?>,
    /** The promise the sheet was opened on, as it was then, so a change made since is noticed. */
    val opened: MutableState<String?>,
    val draft: MutableState<PromiseDraft?>,
    val paid: MutableState<Boolean>,
) {
    /** What was last read, or null before the first read. */
    val card: PromiseCard? get() = model?.data(view.space, subjectId)

    fun open(name: String, row: PromiseCardRow? = null, form: PromiseDraft? = null) {
        model?.clearProblem()
        opened.value = row?.opened?.toString()
        draft.value = form
        paid.value = false
        sheet.value = name
    }

    fun close() {
        sheet.value = null
        opened.value = null
        draft.value = null
        model?.clearProblem()
    }
}

/** The state of the promises of one subject. Called at a place that stays through a turn of the phone. */
@Composable
internal fun rememberPromises(
    of: PromiseOf, subjectId: String, asksCount: Boolean, showWhenEmpty: Boolean,
): Promises {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val view by app.collectionView.collectAsStateWithLifecycle()
    val sheet = rememberSaveable(view.space, subjectId) { mutableStateOf<String?>(null) }
    val opened = rememberSaveable(view.space, subjectId) { mutableStateOf<String?>(null) }
    val draft = rememberSaveable(view.space, subjectId, stateSaver = PromiseDraft.Kept) { mutableStateOf<PromiseDraft?>(null) }
    val paid = rememberSaveable(view.space, subjectId) { mutableStateOf(false) }
    val active = sync.active?.takeIf { it.space == view.space }
    val model: PromisesViewModel? = if (active == null) null else viewModel<PromisesViewModel>(
        key = "promises|$of|$subjectId|${active.space.id}",
        factory = PromisesViewModel.factory(app),
    )
    return Promises(of, subjectId, asksCount, showWhenEmpty, model, view, sheet, opened, draft, paid)
}

/**
 * The promises card for one subject with its sheets, where nothing moves the card about. A page with
 * a list uses [rememberPromises], [PromisesSheets] and [PromisesCard] on their own.
 */
@Composable
internal fun PromisesRoute(
    of: PromiseOf,
    subjectId: String,
    asksCount: Boolean,
    showWhenEmpty: Boolean,
    modifier: Modifier = Modifier,
) {
    val promises = rememberPromises(of, subjectId, asksCount, showWhenEmpty)
    PromisesSheets(promises)
    PromisesCard(promises, modifier)
}

/** Reads the card when the page starts and after each revision of the collection. */
@Composable
internal fun LoadPromises(promises: Promises) {
    val model = promises.model ?: return
    fun load() = model.load(promises.view, promises.of, promises.subjectId, promises.asksCount, promises.showWhenEmpty)
    LifecycleEventEffect(Lifecycle.Event.ON_START) { load() }
    LaunchedEffect(model, promises.view.revision, promises.showWhenEmpty) { load() }
}
