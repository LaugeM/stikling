package app.stikling.plantform

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.ActiveRecords
import app.stikling.LeaveDialog
import app.stikling.Loading
import app.stikling.MainActivity
import app.stikling.PhotoBitmapCache
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.edits.EditWords
import app.stikling.edits.FormQuestion
import app.stikling.edits.NewerVersion
import app.stikling.rememberPhotoCache
import app.stikling.core.plantform.FormDraft
import app.stikling.core.plantform.PlantFormProblem
import app.stikling.photos.AddPhotoButton
import app.stikling.photos.PhotoTarget
import app.stikling.photos.WaitingPhoto
import app.stikling.lowScreen
import app.stikling.plants.ControlShape
import app.stikling.rooms.Hint
import kotlin.time.Clock
import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer

/** Keeps a form with the screen as text. */
internal inline fun <reified D : Any> draftSaver() = draftSaver(serializer<D>())

internal fun <D : Any> draftSaver(serializer: KSerializer<D>): Saver<D?, String> =
    Saver({ it?.let { draft -> Json.encodeToString(serializer, draft) } }, { Json.decodeFromString(serializer, it) })

/** The words on a form that say what it is for. */
internal class FormWords(
    val add: Int, val edit: Int, val missing: Int, val notAllowed: Int, val gone: Int, val photoOfNew: Int,
)

/** A form as it is on screen: what is typed, how far it is, and what can be done with it. */
internal class FormView<D : FormDraft<D>>(
    val state: FormState<D>, val question: FormQuestion, val draft: D?, val canEdit: Boolean, val photos: List<WaitingPhoto>, val photosBusy: Boolean,
    /** One hung and is tried again at the next start, unless the form is left. Or the form came back and its photos aren't read yet. */
    val photoLater: Boolean,
    val update: ((D) -> D) -> Unit, val retry: () -> Unit, val save: () -> Unit, val leave: () -> Unit, val removePhoto: (String) -> Unit,
    /** Null when photos aren't added here. */
    val addPhoto: (@Composable () -> Unit)?,
    /** The wish offered by this rendering, not a later sync or dictionary result. */
    val offeredWishId: String? = null,
) {
    val discardPhotos get() = photos.any { it.draft != null } || photosBusy || photoLater
    val hasPhotos get() = photos.isNotEmpty() || photosBusy || photoLater
    val unsaved get() = draft != null && (draft.changed || hasPhotos)
}

/** What is typed is saved with the screen, and nothing but the person changes it. */
@Composable
internal fun <D : FormDraft<D>> FormRoute(
    app: StiklingApplication, model: FormViewModel<D>, formId: String, drafts: Saver<D?, String>, active: ActiveRecords, revision: Long,
    leave: () -> Unit, saved: () -> Unit, wish: (D, FormState<D>) -> String?, withoutWish: (D) -> D,
    afterSave: ((FormState<D>) -> Unit)? = null, screen: @Composable (FormView<D>) -> Unit,
) {
    var draft by rememberSaveable(formId, active.space.id, stateSaver = drafts) { mutableStateOf<D?>(null) }
    LifecycleStartEffect(model, revision) {
        model.refresh(draft?.openedRow)
        onStopOrDispose {}
    }
    val state by model.state.collectAsStateWithLifecycle()
    val guard = LocalUnsavedForms.current
    // The form as Save was last tapped, to know what was changed after that if the app ends before it hears how it went
    var sent by rememberSaveable(formId, active.space.id, stateSaver = drafts) { mutableStateOf<D?>(null) }
    LaunchedEffect(state.start) {
        val start = state.start ?: return@LaunchedEffect
        val typed = draft
        draft = if (typed == null) start else if (typed.isNew && !start.isNew) typed.continued(start, sent) else typed
    }
    LaunchedEffect(state.saved) {
        if (state.saved) {
            guard?.forget(formId)
            if (afterSave != null) afterSave(state) else saved()
        }
    }

    val target = model.photos
    val photos by app.photos.state.collectAsStateWithLifecycle()
    LaunchedEffect(target) { app.photos.load() }
    // Ordinary inbox photos remain unclaimed until Save. Removal here only deselects them for this form.
    var omitted by rememberSaveable(formId, active.space.id) { mutableStateOf(arrayListOf<String>()) }
    val incoming = if (state.start?.isNew == true) model.offeredInbox.toSet() - omitted.toSet() else emptySet()
    val mine = photos.waiting.orEmpty().filter { it.draft == target.id || it.draft == null && it.id in incoming }
    // Not before both the photos and the records have been read, or a restored form would lose the day it took from them.
    // Once it is saved its photos no longer wait, and that must not change the day either.
    val follows = photos.waiting != null && !photos.readFailed && state.start?.isNew == true && !state.busy && !state.saved
    if (follows) LaunchedEffect(mine, draft == null) {
        val zone = TimeZone.currentSystemDefault()
        val now = Clock.System.now()
        val oldest = mine.minOfOrNull { it.photo.taken(now, zone).first.instant.toLocalDateTime(zone).date }
        draft = draft?.followPhotos(oldest, state.today)
    }
    val activity = LocalActivity.current as? MainActivity
    val photosUnread = photos.waiting == null && guard?.hasPhotos(formId) == true
    val shown = draft
    val offeredWishId = remember(shown, state.batch, state.records, state.dictionary) { shown?.let { wish(it, state) } }
    fun submit(value: D, wishId: String?) {
        sent = value
        model.save(value, incoming, wishId)
    }
    val form = FormView(
        state, model.question, shown, active.canEdit, offeredWishId = offeredWishId, photos = mine, photosBusy = target in photos.busy, photoLater = target in photos.later || photosUnread,
        // What is typed while a save runs would be lost when the form closes, so nothing changes until it is known how it went
        update = { change -> if (model.state.value.let { !it.busy && !it.saved }) draft = draft?.let(change) },
        retry = { model.refresh(draft?.openedRow) }, save = {
            if (shown != null && draft == shown) submit(shown, offeredWishId)
        },
        leave = {
            guard?.forget(formId)
            // Also with none here yet, since one can still be on its way in
            if (!model.state.value.saved) app.photos.drop(target)
            leave()
        },
        removePhoto = { id ->
            if (id in incoming) omitted = ArrayList(omitted + id) else app.photos.drop(target, listOf(id))
        },
        addPhoto = if (!model.addsPhotos) null else ({
            if (activity != null) AddPhotoButton(target in photos.busy, photos.button?.takeIf { it.target == target },
                { activity.photoLaunchers.takePhoto(target) }, { activity.photoLaunchers.chooseFromGallery(target) }, enabled = active.canEdit && !state.busy && !state.saved,
                missing = photos.missingFor(target), onMissingSeen = app.photos::missingSeen,
                // As on the web, a form that starts from photos asks for photos from the gallery
                gallery = when {
                    !model.startsFromPhotos -> null
                    mine.isEmpty() -> R.string.plant_from_photos_pick
                    else -> R.string.plant_from_photos_more
                })
        }),
    )
    // Before the photos are read, a form that came back doesn't know whether it has some
    val known = draft != null && photos.waiting != null
    GuardForm(formId, active.space.id, target.type, if (!state.saved && (form.unsaved || state.busy)) true else if (known || state.saved) false else null,
        form.discardPhotos, form.leave, saving = state.busy)
    CompositionLocalProvider(LocalFormPhotos provides target) { screen(form) }

    if (shown != null && state.errors.any { it.problem == PlantFormProblem.WishNoLongerOpen } && active.canEdit && !state.busy) {
        val stay = model::keepEditingWish
        AlertDialog(
            onDismissRequest = stay,
            title = { Text(stringResource(R.string.wish_acquisition_closed)) },
            text = { Text(stringResource(R.string.wish_acquisition_question)) },
            dismissButton = { TextButton(stay) { Text(stringResource(R.string.plant_form_leave_no)) } },
            confirmButton = {
                TextButton(onClick = {
                    stay()
                    if (draft == shown) {
                        val independent = withoutWish(shown)
                        draft = independent
                        submit(independent, null)
                    }
                }) { Text(stringResource(R.string.wish_acquisition_independent)) }
            },
        )
    }
}

/** The bar over a form, what is shown while there is none, and the question when it is left. [body] is null until it can be drawn. */
@Composable
internal fun <D : FormDraft<D>> FormFrame(
    form: FormView<D>, words: FormWords, backLabel: Int,
    body: (@Composable (save: (() -> Unit)?, Modifier) -> Unit)?,
) {
    val state = form.state
    val draft = form.draft
    val unsaved = form.unsaved
    val leave = form.leave
    var asking by rememberSaveable { mutableStateOf(false) }
    val back = { if (state.busy) Unit else if (unsaved && !state.saved) asking = true else leave() }
    BackHandler(enabled = unsaved || state.busy, onBack = back)

    // A phone on its side has no room for a bar under the form, least of all with the keyboard open
    val low = lowScreen()
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        val title = stringResource(if (draft?.isNew ?: (state.start?.isNew == true)) words.add else words.edit)
        FormHeader(title, backLabel, back) {
            if (low && body != null) SaveButton(state.busy, state.saved, R.string.plant_form_save, form.canEdit && !form.photosBusy, form.save, Modifier.heightIn(min = 48.dp))
        }
        when {
            body != null -> body(form.save.takeUnless { low }, Modifier.weight(1f))
            // Also with a draft: a new one can have been saved just before the app was ended, and deleted before it came back
            state.phase == PlantFormPhase.Gone -> Text(stringResource(words.missing), Modifier.padding(16.dp))
            state.phase == PlantFormPhase.Failed -> Column(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.plant_form_failed), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Button(form.retry, Modifier.heightIn(min = 48.dp), shape = ControlShape) { Text(stringResource(R.string.plants_retry)) }
            }
            else -> Loading(Modifier.padding(32.dp))
        }
    }
    if (asking) LeaveDialog(form.discardPhotos, stay = { asking = false }) {
        asking = false
        leave()
    }
}

/** The top of a form: the way back, what the form is, and Save on a phone on its side. */
@Composable
internal fun FormHeader(title: String, backLabel: Int, back: () -> Unit, save: @Composable () -> Unit) {
    Row(Modifier.widthIn(max = 1240.dp).fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(back) {
            Icon(painterResource(R.drawable.ic_chevron_left), stringResource(backLabel), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        save()
    }
}

@Composable
internal fun SaveButton(busy: Boolean, saved: Boolean, label: Int, enabled: Boolean, save: () -> Unit, modifier: Modifier) {
    val focus = LocalFocusManager.current
    Button({ focus.clearFocus(); save() }, modifier, enabled = enabled && !busy && !saved, shape = ControlShape) {
        Text(stringResource(if (busy) R.string.plant_form_saving else label))
    }
}

/**
 * [second] beside [first] or under it. Both are drawn in the same place in the code whichever it is, so what is open in
 * them stays open when the phone is turned.
 */
@Composable
private fun SideOrUnder(beside: Boolean, first: @Composable () -> Unit, second: @Composable () -> Unit) {
    Layout({
        Box { first() }
        Box { second() }
    }, Modifier.fillMaxWidth()) { (one, two), constraints ->
        val gap = 16.dp.roundToPx()
        val width = if (beside) (constraints.maxWidth - gap) / 2 else constraints.maxWidth
        val a = one.measure(Constraints.fixedWidth(width))
        val b = two.measure(Constraints.fixedWidth(width))
        layout(constraints.maxWidth, if (beside) maxOf(a.height, b.height) else a.height + gap + b.height) {
            a.placeRelative(0, 0)
            if (beside) b.placeRelative(width + gap, 0) else b.placeRelative(0, a.height + gap)
        }
    }
}

/**
 * The form itself, in two columns where there is room. [save] is null when the button is somewhere else than under it.
 * [reveal] opens the parts that hold the fields that were wrong.
 */
@Composable
internal fun <D : FormDraft<D>> FormBody(
    form: FormView<D>, words: FormWords, save: (() -> Unit)?, modifier: Modifier, problems: List<String>, reveal: (Set<String>) -> Unit,
    /** How the form says what is asked about a newer version. Null for one that doesn't ask. */
    edits: EditWords? = null,
    first: @Composable () -> Unit, more: @Composable () -> Unit,
) {
    val state = form.state
    val scroll = rememberScrollState()
    val focus = LocalFocusManager.current
    val errors = remember { FocusRequester() }
    var seen by rememberSaveable { mutableIntStateOf(state.tries) }
    LaunchedEffect(state.tries) {
        if (state.tries == seen) return@LaunchedEffect
        seen = state.tries
        if (state.errors.isEmpty()) return@LaunchedEffect
        reveal(state.errors.mapNotNull { it.field }.toSet())
        // The keyboard goes away, and TalkBack comes along to the list on top
        focus.clearFocus()
        scroll.animateScrollTo(0)
        delay(300)
        try { errors.requestFocus() } catch (_: IllegalStateException) { }
    }
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            val wide = maxWidth >= 720.dp
            Column(
                Modifier.widthIn(max = if (wide) 1240.dp else 660.dp).fillMaxWidth().verticalScroll(scroll)
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (!form.canEdit) Notice(stringResource(words.notAllowed), Modifier)
                if (state.errors.isNotEmpty()) Notice(stringResource(R.string.plant_form_errors), Modifier.focusRequester(errors).focusable(),
                    problems)
                SideOrUnder(wide, { Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { first() } }) { more() }
                if (edits != null) NewerVersion(form.question, edits, enabled = !state.busy && !state.saved, onBringBack = form.save, onLeave = form.leave)
            }
        }
        if (save != null || state.trouble != null || form.photosBusy) {
            HorizontalDivider()
            Column(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val trouble = when (state.trouble) {
                    PlantFormTrouble.NotAllowed -> words.notAllowed
                    PlantFormTrouble.Gone -> words.gone
                    PlantFormTrouble.NotSaved -> R.string.plant_form_not_saved
                    null -> null
                }
                // Read out each time, also when the same thing went wrong again
                if (trouble != null) key(state.tries) {
                    Text(stringResource(trouble), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                }
                if (form.photosBusy) Text(stringResource(R.string.plant_form_photos_wait), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (save != null) SaveButton(state.busy, state.saved, if (form.draft?.isNew == true) words.add else R.string.plant_form_save,
                    form.canEdit && !form.photosBusy, save, Modifier.fillMaxWidth().heightIn(min = 52.dp))
            }
        }
    }
}

/** Where the photos of the form that is drawn wait until it is saved. */
internal val LocalFormPhotos = compositionLocalOf<PhotoTarget?> { null }

/** The photos that are saved with the form: those of something new, or the one a stored plant's name was found from. */
@Composable
internal fun <D : FormDraft<D>> PhotosGroup(form: FormView<D>, words: FormWords, hint: Int? = null) {
    val add = form.addPhoto
    if (add == null && form.photos.isEmpty()) return
    Group(R.string.plant_form_photos) {
        if (hint != null) Hint(stringResource(hint))
        if (form.photos.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (photo in form.photos) key(photo.id) {
                WaitingPhotoTile(photo, !form.state.busy && !form.photosBusy, { form.removePhoto(photo.id) },
                    if (add == null) R.string.identify_kept_photo else words.photoOfNew)
            }
        }
        if (add == null) Hint(stringResource(R.string.identify_kept_hint)) else add()
    }
}

/** The parts of a form that are open. Which ones start open is decided once, so nothing moves while it is filled in. */
@Composable
internal inline fun <reified F : Enum<F>> rememberFolds(crossinline inUse: () -> Set<F>): MutableState<Set<F>> =
    rememberSaveable(stateSaver = Saver<Set<F>, List<String>>({ folds -> folds.map { it.name } }, { names -> names.map { enumValueOf<F>(it) }.toSet() })) {
        mutableStateOf(inUse())
    }

internal fun <F> MutableState<Set<F>>.toggle(fold: F) { value = if (fold in value) value - fold else value + fold }

/** Something that has to be put right, on top of the form. */
@Composable
internal fun Notice(title: String, modifier: Modifier, lines: List<String> = emptyList()) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(12.dp), color = colors.errorContainer, contentColor = colors.onErrorContainer) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(R.drawable.ic_alert), null, Modifier.size(24.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                for (line in lines) Text(line, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** The chrome of a photo tile in a form: the picture's space and a button that removes it. */
@Composable
internal fun PhotoTile(enabled: Boolean, remove: (() -> Unit)?, picture: @Composable BoxScope.() -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Box(Modifier.size(104.dp)) {
        Box(Modifier.matchParentSize().clip(shape).background(MaterialTheme.colorScheme.primaryContainer)) {
            picture()
        }
        if (remove != null) IconButton(remove, Modifier.align(Alignment.TopEnd), enabled = enabled) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.plant_form_photo_remove),
                Modifier.background(MaterialTheme.colorScheme.surface, CircleShape).padding(5.dp).size(18.dp), tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** A photo that waits to be saved, with its thumbnail in the tile. */
@Composable
internal fun WaitingPhotoTile(photo: WaitingPhoto, enabled: Boolean, remove: () -> Unit, alt: Int) {
    val cache = rememberPhotoCache()
    val maxPx = with(LocalDensity.current) { PhotoBitmapCache.bucketPx(104.dp.roundToPx(), 384) }
    val (fileKey, cached) = cache.peekFile(photo.thumbnail, maxPx)
    val image by produceState(cached, photo.id, maxPx, fileKey) {
        value = cached ?: cache.decodeFile(photo.thumbnail, maxPx)
    }
    PhotoTile(enabled, remove) {
        image?.let { Image(it, stringResource(alt), Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}
