package app.stikling.plantform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.LeaveDialog
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.photos.PhotoTarget
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json

/** The parts of the app that keep a stack of open pages. What closes one of them drops every form in it. */
internal enum class FormPlace { Today, Plants, Propagate, More, Search, Problems, PhotoInbox }

/** Belongs to one draft in a ViewModel. Holds no screen callbacks and does not survive process death. */
internal class FormSubmission {
    enum class Phase { Editing, Writing, Saved }
    var phase by mutableStateOf(Phase.Editing)
}

/** Only the forms a particular external destination would close, just before a full-screen page covered the tabs. */
@Serializable
internal data class CoveredTabForms(val space: String = "", val today: List<String> = emptyList(), val link: List<String> = emptyList()) {
    fun ids(inSpace: String, forLink: Boolean) = if (space != inSpace) emptyList() else if (forLink) link else today
}

/** One external action, including its answer, survives recreation without storing screen callbacks or a running write. */
@Serializable
internal data class ExternalFormExit(
    val tabs: CoveredTabForms = CoveredTabForms(),
    val today: Int = 0,
    val questionIn: String? = null,
    private val approvedIn: String? = null,
    private val approvedFor: String? = null,
    private val approvedIds: List<String> = emptyList(),
) {
    fun tap(space: String, link: String?, dirty: Boolean, saving: Boolean, uncover: () -> Unit): ExternalFormExit = when {
        saving || questionIn != null -> this
        dirty -> copy(questionIn = space)
        else -> open(space, link, emptyList(), uncover)
    }

    fun stay() = copy(questionIn = null, approvedIn = null, approvedFor = null, approvedIds = emptyList())

    fun leave(space: String, link: String?, forms: List<UnsavedForm>, saving: Boolean, uncover: () -> Unit): ExternalFormExit =
        if (space != questionIn || saving) this else open(space, link, forms.map { it.ticket }, uncover)

    private fun open(space: String, link: String?, ids: List<String>, uncover: () -> Unit): ExternalFormExit {
        val next = if (link == null) today + 1 else today
        uncover()
        return ExternalFormExit(tabs, next, approvedIn = space, approvedFor = link?.let { "link:$it" } ?: "today:$next",
            approvedIds = ids)
    }

    fun approved(space: String, target: String) = approvedIds.takeIf { approvedIn == space && approvedFor == target }
    fun handled(target: String) = if (approvedFor == target) stay() else this

    companion object {
        val saver = Saver<ExternalFormExit, String>({ Json.encodeToString(it) }, { Json.decodeFromString(it) })
    }
}

/** A form with something typed or added that isn't saved. */
@Serializable
internal data class UnsavedForm(
    val id: String, val place: FormPlace, val space: String,
    /** What its photos are for, when they wait until it is saved: a new plant or propagation, and any wish. Null for the rest. */
    val makes: SubjectType?,
    val photos: Boolean,
    /** A sheet kept only in a ViewModel survives rotation, not process death. Its guard has the same lifetime. */
    @Transient val keptByModelOnly: Boolean = false,
    @Transient val submission: FormSubmission? = null,
    /** A slow page can redraw its old sheet after an agreed exit. Never close a fresh sheet with the same id. */
    val opening: String? = null,
    val dismissed: Boolean = false,
) {
    val ticket get() = opening ?: id
    val needsAnswer get() = !dismissed && !wasSaved
    val wasSaved get() = submission?.phase == FormSubmission.Phase.Saved
    val waiting get() = makes?.let { PhotoTarget(RecordSpace(RecordOwner.Collection, space), it, id, draft = true) }
}

/**
 * Knows every unsaved form, also the ones that aren't drawn because another page covers them, so a tap that would drop
 * some of them can ask first. It is saved with the screen, as what is typed in the forms is.
 */
internal class UnsavedForms(private val dropPhotos: (PhotoTarget) -> Unit, restored: List<UnsavedForm> = emptyList()) {
    private val forms = restored.associateByTo(LinkedHashMap()) { it.id }
    /** How to leave each form that is on screen. */
    private val drawn = mutableMapOf<String, () -> Unit>()
    private val saving = mutableStateMapOf<String, Unit>()
    private var headed: (() -> Unit)? = null
    /** Registered only while the tabs are mounted. A full-screen page takes this snapshot before covering them. */
    var beforeCover: (() -> CoveredTabForms)? = null

    /** The forms the person is being asked about. */
    var asked by mutableStateOf(emptyList<UnsavedForm>())
        private set

    /** True when the question is about nothing but the form on screen. */
    val askedAboutDrawn get() = asked.size == 1 && asked.single().id in drawn

    /** A sheet's actual submission also guards the gap between rotation and its first redraw. */
    val isSaving get() = forms.values.any { it.submission?.phase == FormSubmission.Phase.Writing } || saving.isNotEmpty()

    /** [unsaved] is null until the form has read what it needs to know it. What was known before then still holds. */
    fun draw(form: UnsavedForm, unsaved: Boolean?, saving: Boolean = false, leave: () -> Unit) {
        drawn[form.id] = leave
        if (saving) this.saving[form.id] = Unit else this.saving.remove(form.id)
        val old = forms[form.id]
        if (old?.dismissed == true) {
            if (old.opening == form.opening && old.space == form.space) {
                if (unsaved == null || saving) return
                forget(form.id)
                if (unsaved && !form.wasSaved) leave()
                return
            }
            forms.remove(form.id)
        }
        if (unsaved == true) forms[form.id] = form else if (unsaved == false) {
            forms.remove(form.id)
            // The page can stay drawn while sync closes or changes the form being asked about.
            if (asked.any { it.id == form.id }) stay()
        }
    }

    /** Another page is on top of the form, and it comes back as it was. */
    fun cover(id: String) {
        drawn.remove(id)
        saving.remove(id)
    }

    /** The form was saved or left, or what was typed in it is gone. */
    fun forget(id: String) {
        cover(id)
        forms.remove(id)
        if (asked.any { it.id == id }) stay()
    }

    fun hasCoveredPropagation(space: String) = forms.values.any {
        it.needsAnswer && it.place == FormPlace.Propagate && it.space == space && it.id.startsWith("propagation-sheet|") && it.id !in drawn
    }

    /** The forms above the photo inbox close with it, independently of the covered tabs. */
    fun photoForms(space: String) = forms.values.filter { it.place == FormPlace.PhotoInbox && it.space == space && it.needsAnswer }

    fun knows(id: String) = forms[id]?.needsAnswer == true

    /** It has something unsaved, but its page is covered or still being read. */
    fun knowsUndrawn(id: String) = knows(id) && id !in drawn

    /** It had photos when it was last drawn. A form that came back uses this until its photos are read. */
    fun hasPhotos(id: String) = forms[id]?.let { it.needsAnswer && it.photos } == true

    /** The page of the form is closed, so the photos that waited for it go too, unless it was saved or left by then. */
    fun close(id: String) {
        val waiting = forms[id]?.takeIf { it.needsAnswer }?.waiting
        forget(id)
        waiting?.let(dropPhotos)
    }

    fun forget(place: FormPlace) = forms.values.filter { it.place == place }.forEach { forget(it.id) }

    fun coveredTabs(
        space: String, dropsOnToday: (UnsavedForm, Boolean) -> Boolean, dropsOnLink: (UnsavedForm, Boolean) -> Boolean,
    ): CoveredTabForms {
        val open = forms.values.filter { it.needsAnswer && it.space == space }
        return CoveredTabForms(space, open.filter { dropsOnToday(it, it.id in drawn) }.map { it.ticket },
            open.filter { dropsOnLink(it, it.id in drawn) }.map { it.ticket })
    }

    /** Do not count a model-only sheet after process death or a write that finished before redraw. */
    fun remaining(cover: CoveredTabForms, space: String, forLink: Boolean): List<UnsavedForm> {
        val tickets = cover.ids(space, forLink)
        return forms.values.filter { it.needsAnswer && it.space == space && it.ticket in tickets }
    }

    /** Does [go] at once when it drops no unsaved form, and else asks once about all of them. */
    /** Whether following this route would discard a draft, including a covered one. */
    fun wouldDrop(drops: (UnsavedForm, Boolean) -> Boolean) =
        forms.values.any { it.needsAnswer && drops(it, it.id in drawn) }

    fun ask(drops: (form: UnsavedForm, drawn: Boolean) -> Boolean, go: () -> Unit) = ask(null, drops, go)

    /** [approved] is only for the external tap already confirmed above the tabs, never for a later tap. */
    fun ask(approved: List<String>?, drops: (form: UnsavedForm, drawn: Boolean) -> Boolean, go: () -> Unit) {
        if (isSaving || asked.isNotEmpty()) return
        val lost = forms.values.filter { it.needsAnswer && (drops(it, it.id in drawn) || approved?.contains(it.ticket) == true) }
        if (lost.isEmpty()) return go()
        if (approved != null && lost.all { it.ticket in approved }) {
            discard(lost, alreadyAgreed = true)
            return go()
        }
        headed = go
        asked = lost
    }

    fun stay() {
        asked = emptyList()
        headed = null
    }

    fun leave() {
        if (isSaving) return stay()
        val lost = asked
        val go = headed
        stay()
        discard(lost)
        go?.invoke()
    }

    private fun discard(lost: List<UnsavedForm>, alreadyAgreed: Boolean = false) {
        for (form in lost) {
            val leave = drawn[form.id]
            forget(form.id)
            if (leave != null) leave() else {
                // In particular, Plants keeps its pages. Its note might still be loading after process death.
                if (alreadyAgreed && form.opening != null) forms[form.id] = form.copy(dismissed = true)
                form.waiting?.let(dropPhotos)
            }
        }
    }

    fun save() = Json.encodeToString(forms.values.filterNot { it.keptByModelOnly || it.wasSaved })
    // Position and text can survive process death. A model's write handle only survives rotation.
    // Keep even a now-saved handle: its outcome supersedes earlier serialized metadata.
    fun keptByModels() = forms.values.filter { it.keptByModelOnly || it.submission != null }
}

/** Metadata only, never a composable's callbacks or the navigation someone was being asked about. */
internal class ModelFormSnapshot : ViewModel() {
    var forms: List<UnsavedForm> = emptyList()
}

@Composable
internal fun rememberUnsavedForms(): UnsavedForms {
    val context = LocalContext.current.applicationContext
    val dropPhotos: (PhotoTarget) -> Unit = { (context as StiklingApplication).photos.drop(it) }
    val snapshot = viewModel<ModelFormSnapshot>(key = "unsaved-form-snapshot")
    return rememberSaveable(saver = Saver<UnsavedForms, String>(
        save = { snapshot.forms = it.keptByModels(); it.save() },
        restore = { UnsavedForms(dropPhotos, Json.decodeFromString<List<UnsavedForm>>(it) + snapshot.forms) },
    )) { UnsavedForms(dropPhotos) }
}

@Composable
internal fun UnsavedFormsDialog(forms: UnsavedForms) {
    val asked = forms.asked
    if (asked.isNotEmpty()) LeaveDialog(asked.any { it.photos }, elsewhere = if (forms.askedAboutDrawn) 0 else asked.size,
        stay = forms::stay, leave = forms::leave)
}

internal val LocalUnsavedForms = compositionLocalOf<UnsavedForms?> { null }
internal val LocalFormPlace = compositionLocalOf<FormPlace?> { null }

/** A page whose typed text is kept while it isn't drawn. */
internal class KeptPage {
    var leaving = false
}

private val LocalKeptPage = compositionLocalOf<KeptPage?> { null }

/**
 * A page that keeps its state while another one is shown. Use it for every page that can hold a form. It tells a form
 * that is covered, and comes back, from one that is gone.
 */
@Composable
internal fun SaveableStateHolder.KeepPage(key: Any, content: @Composable () -> Unit) = SaveableStateProvider(key) {
    val page = remember { KeptPage() }
    CompositionLocalProvider(LocalKeptPage provides page, content = content)
    // The last effect is the first to end, so this is known before what is in the page ends. The holder saves its state the same way.
    DisposableEffect(page) { onDispose { page.leaving = true } }
}

/** Tells the guard about the form that is drawn here. */
@Composable
internal fun GuardForm(
    id: String, space: String, makes: SubjectType?, unsaved: Boolean?, photos: Boolean, leave: () -> Unit, saving: Boolean = false,
    keptByModelOnly: Boolean = false, submission: FormSubmission? = null,
) {
    val guard = LocalUnsavedForms.current ?: return
    val place = LocalFormPlace.current ?: return
    val page = LocalKeptPage.current
    val among = LocalOpenForms.current
    val opening = rememberSaveable(space, id) { Uuid.random().toString() }
    SideEffect {
        among?.add(id)
        guard.draw(UnsavedForm(id, place, space, makes, photos, keptByModelOnly, submission, opening), unsaved, saving, leave)
    }
    DisposableEffect(guard, id, page) {
        // Without its page leaving too, as when the sign-in ends, what was typed is gone
        onDispose { if (page?.leaving == false) guard.forget(id) else guard.cover(id) }
    }
}

/** The forms that have been drawn on a stack of pages, and on the stacks inside it, each with the page it was on. */
internal class OpenForms(val pages: MutableMap<String, String> = mutableMapOf()) {
    var outer: OpenForms? = null
    var guard: UnsavedForms? = null

    /** The page on top, which is the one that is drawn. */
    var top = ""

    fun add(id: String) {
        pages[id] = top
        outer?.add(id)
    }

    /**
     * True when the page on top has something unsaved that isn't drawn yet, as while the page is being read after Android
     * stopped the app. The form can't ask by itself then.
     */
    fun hasUndrawn() = guard?.let { known -> pages.any { (id, page) -> page == top && known.knowsUndrawn(id) } } == true

    /** True when what is unsaved on the page on top has photos, which go when it is left. */
    fun hasPhotos() = guard?.let { known -> pages.any { (id, page) -> page == top && known.hasPhotos(id) } } == true

    /** Forgets the forms on [page], which is closed for good. One that wasn't drawn again can't tell by itself. */
    fun close(page: String) = pages.filterValues { it == page }.keys.forEach {
        pages.remove(it)
        guard?.close(it)
    }
}

internal val LocalOpenForms = compositionLocalOf<OpenForms?> { null }

/**
 * Forgets the forms in [ids] that are closed. When the pages they are on are gone, it forgets those and every other form
 * drawn on the pages, which get to know of it through [LocalOpenForms]. [top] is the page that is shown.
 */
@Composable
internal fun rememberOpenForms(ids: List<String>, top: String): OpenForms {
    val drawn = rememberSaveable(saver = Saver<OpenForms, HashMap<String, String>>({ HashMap(it.pages) }, { OpenForms(it.toMutableMap()) })) {
        OpenForms()
    }
    drawn.outer = LocalOpenForms.current
    drawn.guard = LocalUnsavedForms.current
    drawn.top = top
    val guard = LocalUnsavedForms.current ?: return drawn
    val page = LocalKeptPage.current
    val open = remember { mutableSetOf<String>() }
    SideEffect {
        (open - ids.toSet()).forEach(guard::forget)
        open.clear()
        open += ids
    }
    DisposableEffect(guard, page) { onDispose { if (page?.leaving != true) (open + drawn.pages.keys).forEach(guard::forget) } }
    return drawn
}

/** Forgets every form in [place] when what holds its pages is gone, for one that has several stacks of them. */
@Composable
internal fun GuardFormPlace(place: FormPlace) {
    val guard = LocalUnsavedForms.current ?: return
    val page = LocalKeptPage.current
    DisposableEffect(guard, page) { onDispose { if (page?.leaving != true) guard.forget(place) } }
}
