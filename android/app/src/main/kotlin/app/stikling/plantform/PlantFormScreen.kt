package app.stikling.plantform

import android.graphics.BitmapFactory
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.Loading
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.photos.AddPhotoButton
import app.stikling.photos.WaitingPhoto
import app.stikling.lowScreen
import app.stikling.plants.ControlShape
import app.stikling.plants.DiaryText
import app.stikling.rooms.Hint
import app.stikling.today.SubjectNames
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json

private val draftSaver = Saver<PlantFormDraft?, String>({ it?.let { draft -> Json.encodeToString(draft) } }, { Json.decodeFromString(it) })

/**
 * The form for a plant. [formId] is new each time a form is opened, so one that was saved or left never comes back.
 * What is typed is saved with the screen, and nothing but the person changes it.
 */
@Composable
internal fun PlantFormRoute(
    app: StiklingApplication, subject: PlantFormSubject, formId: String, active: ActiveRecords, revision: Long, backLabel: Int,
    leave: () -> Unit, saved: () -> Unit,
) {
    val language = stringResource(R.string.today_language)
    // Another person, role or collection gets a session of its own, so a save can't end up in the wrong one
    val model: PlantFormViewModel = viewModel(key = "plant-form|$formId|${active.space.id}|${active.hashCode()}|$language",
        factory = viewModelFactory { initializer { PlantFormViewModel(app, subject, active, language) } })
    LifecycleStartEffect(model, revision) {
        model.refresh()
        onStopOrDispose {}
    }
    val state by model.state.collectAsStateWithLifecycle()
    var draft by rememberSaveable(stateSaver = draftSaver) { mutableStateOf(null) }
    // The form as Save was last tapped, to know what was changed after that if the app ends before it hears how it went
    var sent by rememberSaveable(stateSaver = draftSaver) { mutableStateOf(null) }
    LaunchedEffect(state.start) {
        val start = state.start ?: return@LaunchedEffect
        val typed = draft
        draft = if (typed == null) start else if (typed.isNew && !start.isNew) typed.continued(start, sent) else typed
    }
    LaunchedEffect(state.saved) { if (state.saved) saved() }

    val target = model.photos
    val photos by app.photos.state.collectAsStateWithLifecycle()
    if (target != null) LaunchedEffect(target) { app.photos.load() }
    val mine = if (target == null) emptyList() else photos.waiting.orEmpty().filter { it.draft == target.id }
    // Not before both the photos and the plant have been read, or a restored form would lose the day it took from them.
    // Once the plant is saved its photos no longer wait, and that must not change the day either.
    val follows = target != null && photos.waiting != null && state.start?.isNew == true && !state.busy && !state.saved
    if (follows) LaunchedEffect(mine, draft == null) {
        val zone = TimeZone.currentSystemDefault()
        val now = Clock.System.now()
        val oldest = mine.minOfOrNull { it.photo.taken(now, zone).first.instant.toLocalDateTime(zone).date }
        draft = draft?.followPhotos(oldest, state.today)
    }
    val activity = LocalActivity.current as? MainActivity
    PlantFormScreen(
        state, draft, active.canEdit, language, backLabel, photos = mine, photosBusy = target in photos.busy && target != null,
        // What is typed while a save runs would be lost when the form closes, so nothing changes until it is known how it went
        update = { change -> if (model.state.value.let { !it.busy && !it.saved }) draft = draft?.let(change) },
        retry = model::refresh, save = {
            draft?.let {
                sent = it
                model.save(it)
            }
        },
        leave = {
            // Also with none here yet, since one can still be on its way in
            if (target != null) app.photos.drop(target)
            leave()
        },
        removePhoto = { if (target != null) app.photos.drop(target, listOf(it)) }, takesPhotos = target != null,
    ) {
        if (target != null && activity != null) AddPhotoButton(target in photos.busy, photos.button?.takeIf { it.target == target },
            { activity.photoLaunchers.takePhoto(target) }, { activity.photoLaunchers.chooseFromGallery(target) }, enabled = !state.busy && !state.saved)
    }
}

@Composable
internal fun PlantFormScreen(
    state: PlantFormState, draft: PlantFormDraft?, canEdit: Boolean, language: String, backLabel: Int, photos: List<WaitingPhoto>, photosBusy: Boolean,
    update: ((PlantFormDraft) -> PlantFormDraft) -> Unit, retry: () -> Unit, save: () -> Unit, leave: () -> Unit, removePhoto: (String) -> Unit,
    takesPhotos: Boolean, addPhoto: @Composable () -> Unit,
) {
    val resources = LocalResources.current
    val records = state.records
    val choices = state.choices
    val unsaved = draft != null && (draft.changed || photos.isNotEmpty() || photosBusy)
    var asking by rememberSaveable { mutableStateOf(false) }
    // Where a tap outside the form was headed, when that is what asked
    var headed by remember { mutableStateOf<(() -> Unit)?>(null) }
    val back = { if (state.busy) Unit else if (unsaved && !state.saved) { headed = null; asking = true } else leave() }
    val hold by rememberUpdatedState { go: () -> Unit -> if (!state.busy) { headed = go; asking = true } }
    val outside = LocalUnsavedForm.current
    if (outside != null && !state.saved && (unsaved || state.busy)) DisposableEffect(outside) {
        outside.ask = { hold(it) }
        onDispose { outside.ask = null }
    }
    BackHandler(enabled = unsaved || state.busy, onBack = back)

    val ui = if (draft == null || records == null || choices == null) null else {
        val units = choices.settings.units
        val text = remember(resources, language, units) { PlantFormText(resources, language == "da", units) }
        val names = remember(resources) { SubjectNames(resources) }
        val days = remember(resources, language) { DiaryText(resources, language) }
        FormUi(draft, state, records, choices, text, names, days, update)
    }
    // A phone on its side has no room for a bar under the form, least of all with the keyboard open
    val low = lowScreen()
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        val title = stringResource(if (draft?.isNew ?: (state.start?.isNew == true)) R.string.plant_form_add else R.string.plant_form_edit)
        Row(Modifier.widthIn(max = 1240.dp).fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) {
                Icon(painterResource(R.drawable.ic_chevron_left), stringResource(backLabel), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            if (low && ui != null) SaveButton(state.busy, state.saved, R.string.plant_form_save, canEdit && !photosBusy, save, Modifier.heightIn(min = 48.dp))
        }
        when {
            ui != null -> Form(ui, state, canEdit, photos, photosBusy, save.takeUnless { low }, removePhoto, addPhoto.takeIf { takesPhotos },
                Modifier.weight(1f))
            draft == null && state.phase == PlantFormPhase.Gone -> Text(stringResource(R.string.plants_missing), Modifier.padding(16.dp))
            state.phase == PlantFormPhase.Failed -> Column(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.plant_form_failed), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Button(retry, Modifier.heightIn(min = 48.dp), shape = ControlShape) { Text(stringResource(R.string.plants_retry)) }
            }
            else -> Loading(Modifier.padding(32.dp))
        }
    }
    if (asking) LeaveDialog(hasPhotos = photos.isNotEmpty() || photosBusy, leave = { leave(); headed?.invoke() }, dismiss = { asking = false })
}

@Composable
internal fun SaveButton(busy: Boolean, saved: Boolean, label: Int, enabled: Boolean, save: () -> Unit, modifier: Modifier) {
    val focus = LocalFocusManager.current
    Button({ focus.clearFocus(); save() }, modifier, enabled = enabled && !busy && !saved, shape = ControlShape) {
        Text(stringResource(if (busy) R.string.plant_form_saving else label))
    }
}

/** [save] is null when the button is somewhere else than under the form. */
@Composable
private fun Form(
    ui: FormUi, state: PlantFormState, canEdit: Boolean, photos: List<WaitingPhoto>, photosBusy: Boolean, save: (() -> Unit)?,
    removePhoto: (String) -> Unit, addPhoto: (@Composable () -> Unit)?, modifier: Modifier,
) {
    val draft = ui.draft
    val scroll = rememberScrollState()
    val focus = LocalFocusManager.current
    // Decided when the form opens, so nothing moves while it is filled in
    val numberOnTop = rememberSaveable { ui.choices.numbersInUse || draft.text("collectionNumber").isNotBlank() }
    val openSure = rememberSaveable { draft.choice("nameQualifier") != null || draft.text("nameNote").isNotBlank() }
    var open by rememberSaveable(stateSaver = Saver<Set<Fold>, List<String>>({ folds -> folds.map { it.name } }, { it.map(Fold::valueOf).toSet() })) {
        mutableStateOf(foldsInUse(draft, ui))
    }
    val errors = remember { FocusRequester() }
    var seen by rememberSaveable { mutableIntStateOf(state.tries) }
    LaunchedEffect(state.tries) {
        if (state.tries == seen) return@LaunchedEffect
        seen = state.tries
        if (state.errors.isEmpty()) return@LaunchedEffect
        val wrong = state.errors.mapNotNull { it.field }.toSet()
        open = open + Fold.entries.filter { fold ->
            fold.fields.any { it in wrong } || fold == Fold.Fields && ui.choices.fields.any { it.id in wrong }
        }
        // The keyboard goes away, and TalkBack comes along to the list on top
        focus.clearFocus()
        scroll.animateScrollTo(0)
        delay(300)
        try { errors.requestFocus() } catch (_: IllegalStateException) { }
    }
    val toggle = { fold: Fold -> open = if (fold in open) open - fold else open + fold }

    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            val wide = maxWidth >= 720.dp
            Column(
                Modifier.widthIn(max = if (wide) 1240.dp else 660.dp).fillMaxWidth().verticalScroll(scroll)
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (!canEdit) Notice(stringResource(R.string.plant_form_not_allowed), Modifier)
                if (state.errors.isNotEmpty()) Notice(stringResource(R.string.plant_form_errors), Modifier.focusRequester(errors).focusable(),
                    state.errors.map { ui.text.problem(it, ui.choices.fields) }.distinct())
                val first: @Composable () -> Unit = {
                    NameGroup(ui, numberOnTop, openSure)
                    PlaceGroup(ui)
                    OriginGroup(ui)
                    if (addPhoto != null) Group(R.string.plant_form_photos) {
                        if (photos.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (photo in photos) key(photo.id) { WaitingPhotoTile(photo, !state.busy && !photosBusy, { removePhoto(photo.id) }, R.string.plant_form_photo_of_new) }
                        }
                        addPhoto()
                        Hint(stringResource(R.string.plant_form_photos_note))
                    }
                    if (!draft.isNew) Group(R.string.plant_form_about) { AboutBox(ui) }
                }
                if (wide) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) { first() }
                    Box(Modifier.weight(1f)) { MoreDetails(ui, numberOnTop, open, toggle) }
                } else {
                    first()
                    MoreDetails(ui, numberOnTop, open, toggle)
                }
            }
        }
        if (save != null || state.trouble != null || photosBusy) {
            HorizontalDivider()
            Column(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val trouble = when (state.trouble) {
                    PlantFormTrouble.NotAllowed -> R.string.plant_form_not_allowed
                    PlantFormTrouble.Gone -> R.string.plant_form_gone
                    PlantFormTrouble.NotSaved -> R.string.plant_form_not_saved
                    null -> null
                }
                // Read out each time, also when the same thing went wrong again
                if (trouble != null) key(state.tries) {
                    Text(stringResource(trouble), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                }
                if (photosBusy) Text(stringResource(R.string.plant_form_photos_wait), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (save != null) SaveButton(state.busy, state.saved, if (draft.isNew) R.string.plant_form_add else R.string.plant_form_save,
                    canEdit && !photosBusy, save, Modifier.fillMaxWidth().heightIn(min = 52.dp))
            }
        }
    }
}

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
internal fun PhotoTile(enabled: Boolean, remove: () -> Unit, picture: @Composable BoxScope.() -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Box(Modifier.size(104.dp)) {
        Box(Modifier.matchParentSize().clip(shape).background(MaterialTheme.colorScheme.primaryContainer)) {
            picture()
        }
        IconButton(remove, Modifier.align(Alignment.TopEnd), enabled = enabled) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.plant_form_photo_remove),
                Modifier.background(MaterialTheme.colorScheme.surface, CircleShape).padding(5.dp).size(18.dp), tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** A photo that waits to be saved, with its thumbnail in the tile. */
@Composable
internal fun WaitingPhotoTile(photo: WaitingPhoto, enabled: Boolean, remove: () -> Unit, alt: Int) {
    val image by produceState<ImageBitmap?>(null, photo.id) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(photo.thumbnail.path)?.asImageBitmap() }
    }
    PhotoTile(enabled, remove) {
        image?.let { Image(it, stringResource(alt), Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/** The question about leaving a form with something typed that is not saved. */
@Composable
internal fun LeaveDialog(hasPhotos: Boolean, leave: () -> Unit, dismiss: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(stringResource(R.string.plant_form_leave_title), style = MaterialTheme.typography.titleLarge) },
        text = {
            Text(listOfNotNull(stringResource(R.string.plant_form_leave_text),
                if (hasPhotos) stringResource(R.string.plant_form_leave_photos) else null).joinToString(" "))
        },
        confirmButton = {
            TextButton({ dismiss(); leave() }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text(stringResource(R.string.plant_form_leave_yes))
            }
        },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.plant_form_leave_no)) } })
}
