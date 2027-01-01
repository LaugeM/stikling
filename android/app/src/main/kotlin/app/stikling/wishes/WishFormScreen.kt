package app.stikling.wishes

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.LeaveDialog
import app.stikling.Loading
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.ShownWhole
import app.stikling.StiklingApplication
import app.stikling.core.edits.EditQuestion
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.PlantNames
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.RecordSpace
import app.stikling.core.wishes.WishError
import app.stikling.core.wishes.WishFallbacks
import app.stikling.core.wishes.WishNames
import app.stikling.core.wishes.WishPriority
import app.stikling.core.wishes.WishScreenRules
import app.stikling.edits.FormQuestion
import app.stikling.edits.NewerVersion
import app.stikling.lowScreen
import app.stikling.photos.AddPhotoButton
import app.stikling.photos.WaitingPhoto
import app.stikling.plantform.Dropdown
import app.stikling.plantform.Group
import app.stikling.plantform.GuardForm
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.NameBoxes
import app.stikling.plantform.Notice
import app.stikling.plantform.PhotoTile
import app.stikling.plantform.SaveButton
import app.stikling.plantform.TextBox
import app.stikling.plantform.WaitingPhotoTile
import app.stikling.plants.ControlShape
import app.stikling.plants.LocalPhoto
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.PickChip
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json

private val draftSaver = Saver<WishFormDraft?, String>(
    save = { it?.let { draft -> Json.encodeToString(draft) } },
    restore = { Json.decodeFromString(it) },
)

/** The fallbacks for names the records do not give, shared by the list and the form. */
internal fun wishFallbacks(resources: android.content.res.Resources) = WishFallbacks(
    unnamed = resources.getString(R.string.wishes_wish_unnamed),
    unknown = resources.getString(R.string.today_name_unknown_plant),
)

/**
 * The form for a wish. [formId] is new each time a form is opened, so one that was saved or left never comes back.
 * What is typed is saved with the screen, and nothing but the person changes it.
 */
@Composable
internal fun WishFormRoute(
    app: StiklingApplication,
    subject: WishFormSubject,
    formId: String,
    active: ActiveRecords,
    revision: Long,
    backLabel: Int,
    leave: () -> Unit,
    saved: () -> Unit,
) {
    val language = stringResource(R.string.today_language)
    val resources = LocalResources.current
    val danish = language == "da"
    val fallbacks = remember(resources) { wishFallbacks(resources) }
    val model: WishFormViewModel = viewModel(
        key = "wish-form|$formId|${active.space.id}|${active.hashCode()}|$language",
        factory = viewModelFactory { initializer { WishFormViewModel(app, subject, formId, active, language, fallbacks) } },
    )
    val state by model.state.collectAsStateWithLifecycle()
    var draft by rememberSaveable(stateSaver = draftSaver) { mutableStateOf<WishFormDraft?>(null) }
    LifecycleStartEffect(model, revision) {
        model.refresh(draft?.row)
        onStopOrDispose {}
    }
    // The form as Save was last tapped, to know what was changed after that if the app ends before it hears how it went
    var sent by rememberSaveable(stateSaver = draftSaver) { mutableStateOf<WishFormDraft?>(null) }
    LaunchedEffect(state.start) {
        val start = state.start?.let { WishFormDraft.fromForm(subject.id, state.isNew, it, danish, state.row, state.photoIds.isNotEmpty()) } ?: return@LaunchedEffect
        val typed = draft
        draft = if (typed == null) start else if (typed.isNew && !start.isNew) typed.continued(start, sent) else typed
    }
    val guard = LocalUnsavedForms.current
    LaunchedEffect(state.saved) {
        if (state.saved) {
            guard?.forget(formId)
            saved()
        }
    }

    val target = model.photos
    val photos by app.photos.state.collectAsStateWithLifecycle()
    LaunchedEffect(target) { app.photos.load() }
    val mine = photos.waiting.orEmpty().filter { it.draft == target.id }
    val activity = LocalActivity.current as? MainActivity
    val photosBusy = target in photos.busy
    // One that came back has them before they are read
    val photosUnread = photos.waiting == null && guard?.hasPhotos(formId) == true
    val hasPhotos = mine.isNotEmpty() || photosBusy || target in photos.later || photosUnread
    val unsaved = draft.let { it != null && (it.changed || hasPhotos) }
    val leaveForm = {
        guard?.forget(formId)
        // One that comes later goes to the wish once that is saved
        if (!model.state.value.saved) app.photos.drop(target)
        leave()
    }
    // Before the photos are read, a form that came back doesn't know whether it has some
    val known = draft != null && photos.waiting != null
    GuardForm(formId, active.space.id, target.type, if (!state.saved && (unsaved || state.busy)) true else if (known || state.saved) false else null,
        hasPhotos, leaveForm, saving = state.busy)

    WishFormScreen(
        state = state,
        question = model.question,
        draft = draft,
        canEdit = active.canEdit,
        backLabel = backLabel,
        photos = mine,
        storedPhotoIds = state.photoIds,
        photosBusy = photosBusy,
        hasPhotos = hasPhotos,
        unsaved = unsaved,
        suggester = state.names,
        catalog = state.catalog,
        danish = danish,
        app = app,
        space = active.space,
        // What is typed while a save runs would be lost when the form closes, so nothing changes until it is known how it went
        update = { change -> if (model.state.value.let { !it.busy && !it.saved }) draft = draft?.let(change) },
        retry = { model.refresh(draft?.row) },
        save = {
            draft?.let {
                sent = it
                model.save(it)
            }
        },
        delete = model::delete,
        leave = leaveForm,
        removePhoto = { id ->
            if (id in state.photoIds) draft = draft?.let { it.copy(removedPhotoIds = it.removedPhotoIds + id) }
            else app.photos.drop(target, listOf(id))
        },
    ) {
        if (activity != null) AddPhotoButton(
            busy = target in photos.busy,
            result = photos.button?.takeIf { it.target == target },
            onTake = { activity.photoLaunchers.takePhoto(target) },
            onChoose = { activity.photoLaunchers.chooseFromGallery(target) },
            enabled = active.canEdit && !state.busy && !state.saved,
            missing = photos.missingFor(target),
            onMissingSeen = app.photos::missingSeen,
        )
    }
}

@Composable
internal fun WishFormScreen(
    state: WishFormState,
    question: FormQuestion,
    draft: WishFormDraft?,
    canEdit: Boolean,
    backLabel: Int,
    photos: List<WaitingPhoto>,
    storedPhotoIds: List<String>,
    photosBusy: Boolean,
    hasPhotos: Boolean,
    unsaved: Boolean,
    suggester: NameSuggester?,
    catalog: WishNames?,
    danish: Boolean,
    app: StiklingApplication,
    space: RecordSpace,
    update: ((WishFormDraft) -> WishFormDraft) -> Unit,
    retry: () -> Unit,
    save: () -> Unit,
    delete: () -> Unit,
    leave: () -> Unit,
    removePhoto: (String) -> Unit,
    addPhoto: @Composable () -> Unit,
) {
    var asking by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val back: () -> Unit = {
        if (state.busy) Unit
        else if (unsaved && !state.saved) asking = true
        else leave()
    }
    BackHandler(enabled = unsaved || state.busy, onBack = back)

    val low = lowScreen()
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        val isNew = draft?.isNew ?: state.isNew
        val title = stringResource(
            if (isNew) R.string.wishes_wishlist_add else R.string.wishes_wish_edit_title,
        )
        Row(
            Modifier.widthIn(max = 1240.dp).fillMaxWidth()
                .padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = back) {
                Icon(painterResource(R.drawable.ic_chevron_left), stringResource(backLabel),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(title, Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            if (low && draft != null) {
                SaveButton(state.busy, state.saved, R.string.plant_form_save, canEdit && !photosBusy, save, Modifier.heightIn(min = 48.dp))
            }
        }
        when {
            // Also when it can't be saved any more, so what was typed can still be read and copied
            draft != null && (state.phase == WishFormPhase.Ready || state.phase == WishFormPhase.Gone) -> WishFormBody(
                state = state,
                question = question,
                draft = draft,
                canEdit = canEdit,
                photos = photos,
                storedPhotoIds = storedPhotoIds,
                photosBusy = photosBusy,
                suggester = suggester,
                catalog = catalog,
                language = if (danish) "da" else "en",
                app = app,
                space = space,
                update = update,
                save = save,
                saveBelow = !low,
                delete = delete,
                leave = leave,
                removePhoto = removePhoto,
                addPhoto = addPhoto,
                modifier = Modifier.weight(1f),
                confirmDelete = confirmDelete,
                setConfirmDelete = { confirmDelete = it },
            )
            draft == null && state.phase == WishFormPhase.Gone ->
                Text(stringResource(R.string.wishes_wish_edit_not_found), Modifier.padding(16.dp))
            state.phase == WishFormPhase.Failed -> Column(
                Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(stringResource(R.string.plant_form_failed),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Button(onClick = retry, Modifier.heightIn(min = 48.dp), shape = ControlShape) {
                    Text(stringResource(R.string.plants_retry))
                }
            }
            else -> Loading(Modifier.padding(32.dp))
        }
    }
    if (asking) LeaveDialog(hasPhotos, stay = { asking = false }) {
        asking = false
        leave()
    }
}

@Composable
private fun WishFormBody(
    state: WishFormState,
    question: FormQuestion,
    draft: WishFormDraft,
    canEdit: Boolean,
    photos: List<WaitingPhoto>,
    storedPhotoIds: List<String>,
    photosBusy: Boolean,
    suggester: NameSuggester?,
    catalog: WishNames?,
    language: String,
    app: StiklingApplication,
    space: RecordSpace,
    update: ((WishFormDraft) -> WishFormDraft) -> Unit,
    save: () -> Unit,
    /** False when Save is at the top, which it is on a low screen. */
    saveBelow: Boolean,
    delete: () -> Unit,
    leave: () -> Unit,
    removePhoto: (String) -> Unit,
    addPhoto: @Composable () -> Unit,
    modifier: Modifier,
    confirmDelete: Boolean,
    setConfirmDelete: (Boolean) -> Unit,
) {
    val scroll = rememberScrollState()
    val focus = LocalFocusManager.current
    var openSure by rememberSaveable {
        mutableStateOf(draft.nameQualifier != null || !draft.nameNote.isNullOrEmpty())
    }
    val errorsFocus = remember { FocusRequester() }
    var seen by rememberSaveable { mutableIntStateOf(state.tries) }

    // The warnings are worked out from what is typed now, for a new wish only
    val warnings = remember(draft, state.plants) { WishScreenRules.warnings(draft.isNew, draft.toForm(), state.plants, language) }

    // What the last try to save said about a box, while what it was about is unchanged
    fun refused(error: WishError, about: (WishFormDraft) -> Any?) =
        error in state.errors && state.refused?.let(about) == about(draft)
    val needsName = refused(WishError.NeedsName) { listOf(it.genus, it.name, it.nameQualifier) }
    val needsSpecies = refused(WishError.QualifierNeedsSpecies) { listOf(it.species, it.nameQualifier) }
    val needsGenus = refused(WishError.QualifierNeedsGenus) { listOf(it.genus, it.nameQualifier) }
    val priceError = when {
        draft.groupedPrice -> R.string.r22_purchase_grouped_price
        draft.priceWrong -> R.string.plant_form_err_not_number
        refused(WishError.NegativePrice) { it.priceText } -> R.string.wishes_wish_price_negative
        else -> null
    }

    // A try with errors: the keyboard goes away, the form scrolls to the top, the notice gets the focus
    LaunchedEffect(state.tries) {
        if (state.tries == seen) return@LaunchedEffect
        seen = state.tries
        if (state.errors.isEmpty()) return@LaunchedEffect
        focus.clearFocus()
        scroll.animateScrollTo(0)
        delay(300)
        try { errorsFocus.requestFocus() } catch (_: IllegalStateException) { }
    }

    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 660.dp).fillMaxWidth().verticalScroll(scroll)
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (!canEdit) Notice(stringResource(R.string.wishes_form_not_allowed), Modifier)
                if (state.errors.isNotEmpty()) {
                    val lines = state.errors.map { error ->
                        val grouped = error == WishError.PriceNotNumber && state.refused?.groupedPrice == true
                        stringResource(if (grouped) R.string.r22_purchase_grouped_price else error.message)
                    }
                    Notice(stringResource(R.string.plant_form_errors), Modifier.focusRequester(errorsFocus).focusable(), lines)
                }

                // Which plant
                Group(R.string.wishes_wish_edit_which_plant) {
                    val needsNameText = stringResource(R.string.wishes_wish_needs_name)
                    val needsSpeciesText = stringResource(R.string.wishes_err_qualifier_needs_species)
                    val needsGenusText = stringResource(R.string.wishes_err_qualifier_needs_genus)
                    // The everyday name under the name boxes, as the web's form shows it
                    val everyday = catalog?.everyday(draft.genus,
                        PlantNames.speciesToLookUp(draft.species, draft.nameQualifier), draft.cultivar)
                        ?.let { stringResource(R.string.wishes_name_everyday, it) }
                    NameBoxes(
                        genus = draft.genus.orEmpty(),
                        species = draft.species.orEmpty(),
                        cultivar = draft.cultivar.orEmpty(),
                        showSpecies = PlantNames.showSpecies(draft.nameQualifier),
                        everyday = everyday,
                        suggester = suggester,
                        errorAt = { key ->
                            when (key) {
                                "genus" -> when {
                                    needsName -> needsNameText
                                    needsGenus -> needsGenusText
                                    else -> null
                                }
                                "species" -> if (needsSpecies) needsSpeciesText else null
                                else -> null
                            }
                        },
                        change = { changes -> update { it.applyChanges(changes) } },
                        genusLabel = R.string.wishes_name_genus,
                        genusExample = R.string.wishes_name_genus_placeholder,
                        speciesLabel = R.string.wishes_name_species,
                        speciesExample = R.string.wishes_name_species_placeholder,
                        cultivarLabel = R.string.wishes_name_cultivar,
                        cultivarExample = R.string.wishes_name_cultivar_placeholder,
                        suggestedLabel = R.string.wishes_name_suggested,
                        nowLabel = R.string.wishes_name_now,
                    )
                    if (openSure || needsSpecies || needsGenus) {
                        Dropdown(
                            label = stringResource(R.string.wishes_name_how_sure),
                            picked = draft.nameQualifier,
                            choices = listOf(
                                null to stringResource(R.string.wishes_name_sure),
                                "Cf" to stringResource(R.string.wishes_name_cf),
                                "Aff" to stringResource(R.string.wishes_name_aff),
                                "Sp" to stringResource(R.string.wishes_name_sp),
                                "Unknown" to stringResource(R.string.wishes_name_lost),
                            ),
                            pick = { picked -> update { it.copy(nameQualifier = picked) } },
                        )
                        TextBox(
                            value = draft.nameNote.orEmpty(),
                            change = { text -> update { it.copy(nameNote = text.ifEmpty { null }) } },
                            label = stringResource(R.string.wishes_name_locality),
                            example = stringResource(R.string.wishes_name_locality_placeholder),
                        )
                    } else {
                        LinkButton(stringResource(R.string.wishes_name_not_sure), { openSure = true })
                    }
                    TextBox(
                        value = draft.name.orEmpty(),
                        change = { text -> update { it.copy(name = text.ifEmpty { null }) } },
                        label = stringResource(R.string.wishes_wish_edit_own_name),
                        example = stringResource(R.string.wishes_wish_edit_own_name_placeholder),
                        help = stringResource(R.string.wishes_wish_edit_name_hint),
                    )
                    // The warnings about plants not got again, from what is typed now
                    if (warnings.size == 1) {
                        val one = warnings[0]
                        val why = one.reason
                        Hint(
                            if (why == null) stringResource(R.string.wishes_would_not_get_again_one_no_why, one.name)
                            else stringResource(R.string.wishes_would_not_get_again_one, one.name, why)
                        )
                    } else if (warnings.size > 1) {
                        Hint(stringResource(R.string.wishes_would_not_get_again_some,
                            warnings.joinToString("; ") { w ->
                                listOfNotNull(w.name, w.reason).joinToString(": ")
                            }))
                    }
                }

                // Getting it
                Group(R.string.wishes_wish_edit_getting_it) {
                    Text(stringResource(R.string.wishes_wish_edit_priority),
                        Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val shown = draft.priority?.let { p ->
                            WishPriority.entries.firstOrNull { it.name == p }
                        } ?: WishPriority.Want
                        for (priority in WishScreenRules.priorities) {
                            PickChip(
                                text = stringResource(priority.label),
                                picked = shown == priority,
                                onClick = { update { it.copy(priority = priority.name) } },
                            )
                        }
                    }
                    TextBox(
                        value = draft.foundAt.orEmpty(),
                        change = { text -> update { it.copy(foundAt = text.ifEmpty { null }) } },
                        label = stringResource(R.string.wishes_wish_edit_found_at),
                        example = stringResource(R.string.wishes_wish_edit_found_at_placeholder),
                    )
                    TextBox(
                        value = draft.priceText,
                        change = { text -> update { it.copy(priceText = text) } },
                        label = stringResource(R.string.wishes_wish_edit_most_to_pay),
                        error = priceError?.let { stringResource(it) },
                        keyboard = KeyboardType.Decimal,
                    )
                    TextBox(
                        value = draft.notes.orEmpty(),
                        change = { text -> update { it.copy(notes = text.ifEmpty { null }) } },
                        label = stringResource(R.string.ci_notes),
                        example = stringResource(R.string.wishes_wish_edit_notes_placeholder),
                        lines = 3,
                    )
                }

                // Photos
                Group(R.string.plant_form_photos) {
                    val visibleStored = storedPhotoIds.filter { it !in draft.removedPhotoIds }
                    if (visibleStored.isNotEmpty() || photos.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (id in visibleStored) {
                                key(id) {
                                    PhotoTile(enabled = !state.busy && !photosBusy, remove = { removePhoto(id) }) {
                                        val picture = PlantPicture(id, null, null)
                                        LocalPhoto(app.media, space, picture,
                                            stringResource(R.string.wishes_wish_edit_photo_alt),
                                            Modifier.fillMaxSize(), crop = true,
                                            shape = RoundedCornerShape(8.dp))
                                    }
                                }
                            }
                            for (photo in photos) {
                                key(photo.id) {
                                    WaitingPhotoTile(photo, enabled = !state.busy && !photosBusy,
                                        remove = { removePhoto(photo.id) },
                                        alt = R.string.wishes_wish_edit_photo_alt)
                                }
                            }
                        }
                    }
                    addPhoto()
                    Hint(stringResource(R.string.wishes_wish_edit_photos_hint))
                }

                // Delete at the bottom when the wish is stored
                if (!draft.isNew && canEdit && state.phase == WishFormPhase.Ready && !state.gone && question.question != EditQuestion.Deleted) {
                    HorizontalDivider()
                    if (confirmDelete) {
                        ShownWhole(Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.wishes_wish_edit_delete_confirm) +
                                if (state.got) " " + stringResource(R.string.wishes_wish_edit_delete_got_note) else "")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = delete,
                                    enabled = !state.busy,
                                    shape = ControlShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error),
                                ) { Text(stringResource(R.string.wishes_wish_edit_delete)) }
                                TextButton(onClick = { setConfirmDelete(false) }) {
                                    Text(stringResource(R.string.cancel))
                                }
                            }
                        }
                    } else {
                        LinkButton(stringResource(R.string.wishes_wish_edit_delete), { setConfirmDelete(true) })
                    }
                }
                NewerVersion(question, wishWords(language), enabled = !state.busy && !state.saved, onBringBack = save, onLeave = leave,
                    goneNote = if (draft.hadPhotos) stringResource(R.string.newer_gone_photos) else null)
            }
        }
        if (saveBelow || state.trouble != null || photosBusy) {
            HorizontalDivider()
            Column(
                Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val trouble = when (state.trouble) {
                    WishFormTrouble.NotAllowed -> R.string.wishes_form_not_allowed
                    WishFormTrouble.Gone -> R.string.wishes_form_gone
                    WishFormTrouble.NotSaved -> R.string.plant_form_not_saved
                    WishFormTrouble.NotDeleted -> R.string.wishes_form_not_deleted
                    null -> null
                }
                if (trouble != null) key(state.tries) {
                    Text(stringResource(trouble),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error)
                }
                if (photosBusy) {
                    Text(stringResource(R.string.plant_form_photos_wait),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (saveBelow) {
                    SaveButton(state.busy, state.saved, R.string.plant_form_save,
                        canEdit && !photosBusy, save,
                        Modifier.fillMaxWidth().heightIn(min = 52.dp))
                }
            }
        }
    }
}
