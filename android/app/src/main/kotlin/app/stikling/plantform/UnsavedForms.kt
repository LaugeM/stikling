package app.stikling.plantform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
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
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json

/** The parts of the app that keep a stack of open pages. What closes one of them drops every form in it. */
internal enum class FormPlace { Today, Plants, Propagate, More, Search, Problems }

/** Belongs to one draft in a ViewModel. Holds no screen callbacks and does not survive process death. */
internal class FormSubmission {
    enum class Phase { Editing, Writing, Saved }
    var phase by mutableStateOf(Phase.Editing)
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
) {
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
    private val saving = mutableSetOf<String>()
    private var headed: (() -> Unit)? = null

    /** The forms the person is being asked about. */
    var asked by mutableStateOf(emptyList<UnsavedForm>())
        private set

    /** True when the question is about nothing but the form on screen. */
    val askedAboutDrawn get() = asked.size == 1 && asked.single().id in drawn

    /** A sheet's actual submission also guards the gap between rotation and its first redraw. */
    val isSaving get() = forms.values.any { it.submission?.phase == FormSubmission.Phase.Writing } || drawn.keys.any { it in saving }

    /** [unsaved] is null until the form has read what it needs to know it. What was known before then still holds. */
    fun draw(form: UnsavedForm, unsaved: Boolean?, saving: Boolean = false, leave: () -> Unit) {
        drawn[form.id] = leave
        if (saving) this.saving.add(form.id) else this.saving.remove(form.id)
        if (unsaved == true) forms[form.id] = form else if (unsaved == false) {
            forms.remove(form.id)
            // The page can stay drawn while sync closes or changes the form being asked about.
            if (asked.any { it.id == form.id }) stay()
        }
    }

    /** Another page is on top of the form, and it comes back as it was. */
    fun cover(id: String) {
        drawn.remove(id)
    }

    /** The form was saved or left, or what was typed in it is gone. */
    fun forget(id: String) {
        drawn.remove(id)
        forms.remove(id)
        if (asked.any { it.id == id }) stay()
    }

    fun hasCoveredPropagation(space: String) = forms.values.any {
        !it.wasSaved && it.place == FormPlace.Propagate && it.space == space && it.id.startsWith("propagation-sheet|") && it.id !in drawn
    }

    fun knows(id: String) = forms[id]?.wasSaved == false

    /** It has something unsaved, but its page is covered or still being read. */
    fun knowsUndrawn(id: String) = knows(id) && id !in drawn

    /** It had photos when it was last drawn. A form that came back uses this until its photos are read. */
    fun hasPhotos(id: String) = forms[id]?.photos == true

    /** The page of the form is closed, so the photos that waited for it go too, unless it was saved or left by then. */
    fun close(id: String) {
        val waiting = forms[id]?.waiting
        forget(id)
        waiting?.let(dropPhotos)
    }

    fun forget(place: FormPlace) = forms.values.filter { it.place == place }.forEach { forget(it.id) }

    /** Does [go] at once when it drops no unsaved form, and else asks once about all of them. */
    fun ask(drops: (form: UnsavedForm, drawn: Boolean) -> Boolean, go: () -> Unit) {
        if (isSaving || asked.isNotEmpty()) return
        val lost = forms.values.filter { !it.wasSaved && drops(it, it.id in drawn) }
        if (lost.isEmpty()) return go()
        headed = go
        asked = lost
    }

    fun stay() {
        asked = emptyList()
        headed = null
    }

    fun leave() {
        val lost = asked
        val go = headed
        stay()
        for (form in lost) {
            val leave = drawn[form.id]
            forget(form.id)
            if (leave != null) leave() else form.waiting?.let(dropPhotos)
        }
        go?.invoke()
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
    SideEffect {
        among?.add(id)
        guard.draw(UnsavedForm(id, place, space, makes, photos, keptByModelOnly, submission), unsaved, saving, leave)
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
