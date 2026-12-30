package app.stikling.growing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.flowering.FlowerStage
import app.stikling.core.leaves.LeafForm
import app.stikling.core.leaves.LoggedLeaf
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.FloweringPeriod
import app.stikling.photos.PhotoTarget
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The open sheet and what is typed in it, which stays when the app is stopped. */
@Serializable
internal data class GrowingDraft(
    val sheet: Sheets,
    /** The opening of the form. The photos of a new leaf wait for it. */
    val token: String = Uuid.random().toString(),
    /** Null is today, also when midnight passes while the sheet is open. */
    val day: String? = null,
    val saved: FlowerStage? = null,
    val buds: String? = null, val flower: String? = null, val until: String? = null,
    /** The marks of the flowering that is shown. */
    val marks: List<String> = emptyList(),
    /** The leaf as it was when the form opened, as JSON. Null for a new one. */
    val opened: String? = null,
    val leaf: LeafForm? = null,
    val noteOpen: Boolean = false, val removing: Boolean = false,
) {
    enum class Sheets { Mark, Marked, Past, Period, Leaf }

    companion object {
        val Kept = Saver<GrowingDraft?, String>({ Json.encodeToString(it) }, { Json.decodeFromString(it) })
    }
}

/**
 * What the cards, the sheets and the menu rows about flowerings and leaves share for one plant or propagation. A page keeps
 * it outside its list and draws the sheets there, so a sheet stays when its card scrolls away.
 */
internal class Growing(
    val type: SubjectType, val subjectId: String, val app: StiklingApplication, val view: CollectionView, val canEdit: Boolean,
    /** Null until there is a collection to read. */
    val model: GrowingViewModel?,
    private val state: MutableState<GrowingDraft?>,
    val words: FloweringWords,
) {
    var draft by state

    /** What was last read, or null before the first read. */
    val read: GrowingRead? get() = model?.data(view.space)

    fun photosOf(draft: GrowingDraft) = PhotoTarget(view.space, type, draft.token, draft = true)

    private fun open(next: GrowingDraft) {
        model?.clearProblem()
        draft = next
    }

    fun openMark() = open(GrowingDraft(GrowingDraft.Sheets.Mark))
    fun openPast() = open(GrowingDraft(GrowingDraft.Sheets.Past))
    fun openPeriod(period: FloweringPeriod) = open(GrowingDraft(GrowingDraft.Sheets.Period, marks = period.marks.map { it.id }))
    fun openNewLeaf() = open(GrowingDraft(GrowingDraft.Sheets.Leaf))

    fun openLeaf(logged: LoggedLeaf) {
        val row = read?.leafRows?.get(logged.leaf.id) ?: return
        val form = LeafForm.of(RawRecord.read(view.space, RecordKinds.leaves.name, row))
        open(GrowingDraft(GrowingDraft.Sheets.Leaf, opened = row, leaf = form, noteOpen = !form.note.isNullOrBlank()))
    }

    fun close() {
        // Photos that were picked and never saved belong to nothing
        draft?.let { if (it.sheet == GrowingDraft.Sheets.Leaf && it.opened == null) app.photos.drop(photosOf(it)) }
        shut()
    }

    /** Closes what was saved. */
    fun shut() {
        draft = null
        model?.clearProblem()
    }

    companion object {
        const val MARK = "mark"
        const val LEAF = "leaf"
    }
}

/** Called at a place that stays through a turn of the phone. */
@Composable
internal fun rememberGrowing(type: SubjectType, subjectId: String): Growing {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val view by app.collectionView.collectAsStateWithLifecycle()
    val state = rememberSaveable(view.space, subjectId, stateSaver = GrowingDraft.Kept) { mutableStateOf<GrowingDraft?>(null) }
    val active = sync.active?.takeIf { it.space == view.space }
    val model: GrowingViewModel? = if (active == null) null else viewModel<GrowingViewModel>(
        key = GrowingViewModel.key(type, subjectId, active.space), factory = GrowingViewModel.factory(app),
    )
    val language = stringResource(R.string.today_language)
    val resources = LocalResources.current
    val words = remember(resources, language) { FloweringWords(resources, language) }
    return Growing(type, subjectId, app, view, active?.canEdit == true, model, state, words)
}

/** Reads the records when the page starts and after each revision of the collection. */
@Composable
internal fun LoadGrowing(growing: Growing) {
    val model = growing.model ?: return
    fun load() = model.load(growing.view, growing.type, growing.subjectId)
    LifecycleEventEffect(Lifecycle.Event.ON_START) { load() }
    LaunchedEffect(model, growing.view.revision) { load() }
}
