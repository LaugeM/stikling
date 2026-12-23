package app.stikling.wishes

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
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
import app.stikling.core.names.NameSuggester
import app.stikling.core.wishes.WishError
import app.stikling.core.wishes.WishFallbacks
import app.stikling.core.wishes.WishForm
import app.stikling.core.wishes.WishPriority
import app.stikling.core.wishes.WishScreenRules
import app.stikling.lowScreen
import app.stikling.photos.AddPhotoButton
import app.stikling.photos.WaitingPhoto
import app.stikling.plantform.LocalUnsavedForm
import app.stikling.plantform.NameBoxes
import app.stikling.plants.ControlShape
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.PickChip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What is typed in the form, saved with the screen. The price is kept as text, comma or point. */
@Serializable
internal data class WishFormDraft(
    val id: String,
    val isNew: Boolean,
    val genus: String? = null,
    val species: String? = null,
    val cultivar: String? = null,
    val nameQualifier: String? = null,
    val priority: String? = null,
    val nameNote: String? = null,
    val name: String? = null,
    val foundAt: String? = null,
    val notes: String? = null,
    val priceText: String = "",
    val removedPhotoIds: List<String> = emptyList(),
    val openedJson: String = "",
) {
    fun toForm(): WishForm {
        val price = priceText.trim().takeIf { it.isNotEmpty() }?.let { text ->
            text.replace(',', '.').toDoubleOrNull()?.let { JsonPrimitive(it) }
        }
        return WishForm(genus, species, cultivar, nameQualifier, priority, nameNote, name, foundAt, notes, price)
    }

    val priceWrong: Boolean get() {
        val text = priceText.trim()
        if (text.isEmpty()) return false
        return text.replace(',', '.').toDoubleOrNull() == null
    }

    val changed: Boolean get() {
        if (removedPhotoIds.isNotEmpty()) return true
        if (openedJson.isEmpty()) return true
        val opened = runCatching { Json.decodeFromString<WishFormDraft>(openedJson) }.getOrNull() ?: return true
        return genus != opened.genus || species != opened.species || cultivar != opened.cultivar ||
            nameQualifier != opened.nameQualifier || priority != opened.priority ||
            nameNote != opened.nameNote || name != opened.name || foundAt != opened.foundAt ||
            notes != opened.notes || priceText != opened.priceText
    }

    fun applyChanges(changes: Map<String, String>): WishFormDraft {
        var next = this
        for ((key, value) in changes) {
            next = when (key) {
                "genus" -> next.copy(genus = value.ifEmpty { null })
                "species" -> next.copy(species = value.ifEmpty { null })
                "cultivar" -> next.copy(cultivar = value.ifEmpty { null })
                else -> next
            }
        }
        return next
    }

    companion object {
        fun fromForm(id: String, isNew: Boolean, form: WishForm): WishFormDraft {
            val priceText = (form.mostToPay as? JsonPrimitive)
                ?.takeIf { it != JsonNull }?.contentOrNull ?: ""
            val draft = WishFormDraft(
                id, isNew, form.genus, form.species, form.cultivar, form.nameQualifier,
                form.priority, form.nameNote, form.name, form.foundAt, form.notes, priceText,
            )
            return draft.copy(openedJson = Json.encodeToString(draft.copy(openedJson = "")))
        }
    }
}

private val draftSaver = Saver<WishFormDraft?, String>(
    save = { it?.let { draft -> Json.encodeToString(draft) } },
    restore = { Json.decodeFromString(it) },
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
    val fallbacks = remember(resources) {
        WishFallbacks(
            unnamed = resources.getString(R.string.wishes_wish_unnamed),
            unknown = resources.getString(R.string.wishes_name_lost),
        )
    }
    val model: WishFormViewModel = viewModel(
        key = "wish-form|$formId|${active.space.id}|${active.hashCode()}|$language",
        factory = viewModelFactory { initializer { WishFormViewModel(app, subject, active, language, fallbacks) } },
    )
    LifecycleStartEffect(model, revision) {
        model.refresh()
        onStopOrDispose {}
    }
    val state by model.state.collectAsStateWithLifecycle()
    var draft by rememberSaveable(stateSaver = draftSaver) { mutableStateOf<WishFormDraft?>(null) }
    LaunchedEffect(state.start) {
        val start = state.start ?: return@LaunchedEffect
        if (draft == null) draft = WishFormDraft.fromForm(subject.id, state.isNew, start)
    }
    LaunchedEffect(state.saved) { if (state.saved) saved() }

    val target = model.photos
    val photos by app.photos.state.collectAsStateWithLifecycle()
    LaunchedEffect(target) { app.photos.load() }
    val mine = photos.waiting.orEmpty().filter { it.draft == target.id }
    val activity = LocalActivity.current as? MainActivity

    WishFormScreen(
        state = state,
        draft = draft,
        canEdit = active.canEdit,
        backLabel = backLabel,
        photos = mine,
        storedPhotoIds = state.photoIds,
        photosBusy = target in photos.busy,
        suggester = model.suggester,
        update = { change -> if (!state.busy && !state.saved) draft = draft?.let(change) },
        retry = model::refresh,
        save = {
            val d = draft
            if (d != null && !d.priceWrong) model.save(d.toForm(), d.removedPhotoIds)
        },
        delete = model::delete,
        leave = {
            app.photos.drop(target)
            leave()
        },
        removePhoto = { id ->
            if (state.photoIds.contains(id)) {
                draft = draft?.copy(removedPhotoIds = (draft?.removedPhotoIds ?: emptyList()) + id)
            } else {
                app.photos.drop(target, listOf(id))
            }
        },
    ) {
        if (activity != null) AddPhotoButton(
            busy = target in photos.busy,
            result = photos.button?.takeIf { it.target == target },
            onTake = { activity.photoLaunchers.takePhoto(target) },
            onChoose = { activity.photoLaunchers.chooseFromGallery(target) },
            enabled = !state.busy && !state.saved,
        )
    }
}

@Composable
internal fun WishFormScreen(
    state: WishFormState,
    draft: WishFormDraft?,
    canEdit: Boolean,
    backLabel: Int,
    photos: List<WaitingPhoto>,
    storedPhotoIds: List<String>,
    photosBusy: Boolean,
    suggester: NameSuggester?,
    update: ((WishFormDraft) -> WishFormDraft) -> Unit,
    retry: () -> Unit,
    save: () -> Unit,
    delete: () -> Unit,
    leave: () -> Unit,
    removePhoto: (String) -> Unit,
    addPhoto: @Composable () -> Unit,
) {
    val unsaved = draft != null && (draft.changed || photos.isNotEmpty() || photosBusy)
    var asking by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var headed by remember { mutableStateOf<(() -> Unit)?>(null) }
    val back: () -> Unit = {
        if (state.busy) Unit
        else if (unsaved && !state.saved) { headed = null; asking = true }
        else leave()
    }
    val hold by rememberUpdatedState { go: () -> Unit -> if (!state.busy) { headed = go; asking = true } }
    val outside = LocalUnsavedForm.current
    if (outside != null && !state.saved && (unsaved || state.busy)) DisposableEffect(outside) {
        outside.ask = { hold(it) }
        onDispose { outside.ask = null }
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
                WishSaveButton(state, canEdit && !photosBusy, save, Modifier.heightIn(min = 48.dp))
            }
        }
        when {
            draft != null && state.phase == WishFormPhase.Ready -> WishFormBody(
                state = state,
                draft = draft,
                canEdit = canEdit,
                photos = photos,
                storedPhotoIds = storedPhotoIds,
                photosBusy = photosBusy,
                suggester = suggester,
                update = update,
                save = if (low) null else save,
                delete = delete,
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
                Text(stringResource(R.string.wishes_wish_edit_save_error, ""),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Button(onClick = retry, Modifier.heightIn(min = 48.dp), shape = ControlShape) {
                    Text(stringResource(R.string.plants_retry))
                }
            }
            else -> Loading(Modifier.padding(32.dp))
        }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(stringResource(R.string.plant_form_leave_title),
            style = MaterialTheme.typography.titleLarge) },
        text = {
            Text(listOfNotNull(stringResource(R.string.plant_form_leave_text),
                if (photos.isEmpty() && !photosBusy) null else stringResource(R.string.plant_form_leave_photos))
                .joinToString(" "))
        },
        confirmButton = {
            TextButton(
                onClick = { asking = false; leave(); headed?.invoke() },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.plant_form_leave_yes)) }
        },
        dismissButton = {
            TextButton(onClick = { asking = false }) { Text(stringResource(R.string.plant_form_leave_no)) }
        },
    )
}

@Composable
private fun WishSaveButton(state: WishFormState, enabled: Boolean, save: () -> Unit, modifier: Modifier) {
    val focus = LocalFocusManager.current
    Button(
        onClick = { focus.clearFocus(); save() },
        modifier = modifier,
        enabled = enabled && !state.busy && !state.saved,
        shape = ControlShape,
    ) {
        Text(stringResource(if (state.busy) R.string.plant_form_saving else R.string.plant_form_save))
    }
}

@Composable
private fun WishFormBody(
    state: WishFormState,
    draft: WishFormDraft,
    canEdit: Boolean,
    photos: List<WaitingPhoto>,
    storedPhotoIds: List<String>,
    photosBusy: Boolean,
    suggester: NameSuggester?,
    update: ((WishFormDraft) -> WishFormDraft) -> Unit,
    save: (() -> Unit)?,
    delete: () -> Unit,
    removePhoto: (String) -> Unit,
    addPhoto: @Composable () -> Unit,
    modifier: Modifier,
    confirmDelete: Boolean,
    setConfirmDelete: (Boolean) -> Unit,
) {
    val scroll = rememberScrollState()
    var openSure by rememberSaveable {
        mutableStateOf(draft.nameQualifier != null || !draft.nameNote.isNullOrEmpty())
    }

    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 660.dp).fillMaxWidth().verticalScroll(scroll)
                    .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (!canEdit) WishNotice(stringResource(R.string.plant_form_not_allowed), Modifier)
                if (state.errors.isNotEmpty()) {
                    WishNotice(stringResource(R.string.plant_form_errors), Modifier,
                        state.errors.map { error ->
                            stringResource(when (error) {
                                WishError.NeedsName -> R.string.wishes_wish_needs_name
                                WishError.QualifierNeedsSpecies -> R.string.wishes_err_qualifier_needs_species
                                WishError.QualifierNeedsGenus -> R.string.wishes_err_qualifier_needs_genus
                                WishError.NegativePrice -> R.string.wishes_wish_price_negative
                            })
                        }.distinct())
                }

                // Which plant
                WishGroup(R.string.wishes_wish_edit_which_plant) {
                    // Pre-compute error texts, since the error lambda is not a composable context
                    val needsName = stringResource(R.string.wishes_wish_needs_name)
                    val needsSpecies = stringResource(R.string.wishes_err_qualifier_needs_species)
                    val needsGenus = stringResource(R.string.wishes_err_qualifier_needs_genus)
                    val hasNeedsName = state.errors.contains(WishError.NeedsName)
                    val hasNeedsSpecies = state.errors.contains(WishError.QualifierNeedsSpecies)
                    val hasNeedsGenus = state.errors.contains(WishError.QualifierNeedsGenus)
                    NameBoxes(
                        genus = draft.genus.orEmpty(),
                        species = draft.species.orEmpty(),
                        cultivar = draft.cultivar.orEmpty(),
                        nameQualifier = draft.nameQualifier,
                        suggester = suggester,
                        errorAt = { key ->
                            when (key) {
                                "genus" -> if (hasNeedsName || hasNeedsGenus) needsGenus else if (hasNeedsName) needsName else null
                                "species" -> if (hasNeedsSpecies) needsSpecies else null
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
                    if (openSure || state.errors.any {
                        it == WishError.QualifierNeedsSpecies || it == WishError.QualifierNeedsGenus
                    }) {
                        WishChoiceBox(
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
                        WishTextBox(
                            value = draft.nameNote.orEmpty(),
                            change = { text -> update { it.copy(nameNote = text.ifEmpty { null }) } },
                            label = stringResource(R.string.wishes_name_locality),
                            example = stringResource(R.string.wishes_name_locality_placeholder),
                        )
                    } else {
                        LinkButton(stringResource(R.string.wishes_name_not_sure), { openSure = true })
                    }
                    WishTextBox(
                        value = draft.name.orEmpty(),
                        change = { text -> update { it.copy(name = text.ifEmpty { null }) } },
                        label = stringResource(R.string.wishes_wish_edit_own_name),
                        example = stringResource(R.string.wishes_wish_edit_own_name_placeholder),
                        help = stringResource(R.string.wishes_wish_edit_name_hint),
                    )
                    for (warning in state.warnings) {
                        val why = warning.reason
                        Hint(
                            if (why == null) stringResource(R.string.wishes_would_not_get_again_one_no_why, warning.name)
                            else stringResource(R.string.wishes_would_not_get_again_one, warning.name, why)
                        )
                    }
                }

                // Getting it
                WishGroup(R.string.wishes_wish_edit_getting_it) {
                    Text(stringResource(R.string.wishes_wish_edit_priority),
                        Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val shown = draft.priority?.let { p ->
                            WishPriority.entries.firstOrNull { it.name == p }
                        } ?: WishPriority.Want
                        for (priority in WishScreenRules.priorities) {
                            PickChip(
                                text = stringResource(when (priority) {
                                    WishPriority.MustHave -> R.string.wishes_wish_priority_must_have
                                    WishPriority.Want -> R.string.wishes_wish_priority_want
                                    WishPriority.Maybe -> R.string.wishes_wish_priority_maybe
                                }),
                                picked = shown == priority,
                                onClick = { update { it.copy(priority = priority.name) } },
                            )
                        }
                    }
                    WishTextBox(
                        value = draft.foundAt.orEmpty(),
                        change = { text -> update { it.copy(foundAt = text.ifEmpty { null }) } },
                        label = stringResource(R.string.wishes_wish_edit_found_at),
                        example = stringResource(R.string.wishes_wish_edit_found_at_placeholder),
                    )
                    WishTextBox(
                        value = draft.priceText,
                        change = { text -> update { it.copy(priceText = text) } },
                        label = stringResource(R.string.wishes_wish_edit_most_to_pay),
                        error = if (draft.priceWrong) stringResource(R.string.wishes_wish_price_negative) else null,
                        keyboard = KeyboardType.Decimal,
                    )
                    WishTextBox(
                        value = draft.notes.orEmpty(),
                        change = { text -> update { it.copy(notes = text.ifEmpty { null }) } },
                        label = stringResource(R.string.wishes_wish_edit_getting_it),
                        example = stringResource(R.string.wishes_wish_edit_notes_placeholder),
                        lines = 3,
                    )
                }

                // Photos
                WishGroup(R.string.wishes_wish_edit_which_plant) {
                    val visibleStored = storedPhotoIds.filter { it !in draft.removedPhotoIds }
                    if (visibleStored.isNotEmpty() || photos.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (id in visibleStored) {
                                key(id) { WishStoredPhotoTile(enabled = !state.busy && !photosBusy) { removePhoto(id) } }
                            }
                            for (photo in photos) {
                                key(photo.id) {
                                    WishPhotoTile(photo, enabled = !state.busy && !photosBusy) { removePhoto(photo.id) }
                                }
                            }
                        }
                    }
                    addPhoto()
                    Hint(stringResource(R.string.wishes_wish_edit_photos_hint))
                }

                // Delete at the bottom when the wish is stored
                if (!draft.isNew) {
                    HorizontalDivider()
                    if (confirmDelete) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.wishes_wish_edit_delete_confirm) +
                                if (state.got) " " + stringResource(R.string.wishes_wish_edit_delete_got_note) else "")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = delete,
                                    enabled = !state.busy,
                                    shape = ControlShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error),
                                ) { Text(stringResource(R.string.more_delete)) }
                                TextButton(onClick = { setConfirmDelete(false) }) {
                                    Text(stringResource(R.string.cancel))
                                }
                            }
                        }
                    } else {
                        LinkButton(stringResource(R.string.more_delete), { setConfirmDelete(true) })
                    }
                }
            }
        }
        if (save != null || state.trouble != null || photosBusy) {
            HorizontalDivider()
            Column(
                Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val trouble = when (state.trouble) {
                    WishFormTrouble.NotAllowed -> R.string.plant_form_not_allowed
                    WishFormTrouble.Gone -> R.string.wishes_wish_edit_not_found
                    WishFormTrouble.NotSaved -> R.string.wishes_wish_edit_save_error
                    null -> null
                }
                if (trouble != null) key(state.tries) {
                    Text(stringResource(trouble, ""),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error)
                }
                if (photosBusy) {
                    Text(stringResource(R.string.plant_form_photos_wait),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (save != null) {
                    WishSaveButton(state, canEdit && !photosBusy, save,
                        Modifier.fillMaxWidth().heightIn(min = 52.dp))
                }
            }
        }
    }
}

@Composable
private fun WishGroup(title: Int, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

@Composable
private fun WishNotice(title: String, modifier: Modifier, lines: List<String> = emptyList()) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(12.dp),
        color = colors.errorContainer,
        contentColor = colors.onErrorContainer,
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(R.drawable.ic_alert), null, Modifier.size(24.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                for (line in lines) Text(line, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun WishTextBox(
    value: String,
    change: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    example: String? = null,
    help: String? = null,
    error: String? = null,
    lines: Int = 1,
    keyboard: KeyboardType = KeyboardType.Text,
) {
    Column(modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = change,
            modifier = Modifier.fillMaxWidth().semantics { if (error != null) error(error) },
            label = { Text(label) },
            placeholder = example?.let { { Text(it) } },
            isError = error != null,
            singleLine = lines == 1,
            minLines = lines,
            shape = ControlShape,
            keyboardOptions = KeyboardOptions(
                keyboardType = keyboard,
                imeAction = if (lines > 1) ImeAction.Default else ImeAction.Next,
            ),
        )
        if (error != null) {
            Text(error, Modifier.padding(start = 4.dp, top = 4.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        if (help != null) {
            Text(help, Modifier.padding(start = 4.dp, top = 4.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun WishChoiceBox(
    label: String,
    picked: String?,
    choices: List<Pair<String?, String>>,
    pick: (String?) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val shown = choices.firstOrNull { it.first == picked }?.second ?: picked.orEmpty()
    Column {
        Box {
            Surface(
                onClick = { open = true },
                modifier = Modifier.fillMaxWidth().semantics {
                    role = Role.DropdownList
                    contentDescription = "$label: $shown"
                },
                shape = ControlShape,
                color = MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Row(
                    Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(label, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(shown, style = MaterialTheme.typography.bodyLarge)
                    }
                    Icon(painterResource(R.drawable.ic_chevron_down), null,
                        Modifier.padding(start = 8.dp).size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for ((value, text) in choices) {
                    DropdownMenuItem(
                        text = { Text(text) },
                        onClick = { pick(value); open = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun WishPhotoTile(photo: WaitingPhoto, enabled: Boolean, remove: () -> Unit) {
    val image by produceState<ImageBitmap?>(null, photo.id) {
        value = withContext(Dispatchers.IO) {
            BitmapFactory.decodeFile(photo.thumbnail.path)?.asImageBitmap()
        }
    }
    val shape = RoundedCornerShape(8.dp)
    Box(Modifier.size(104.dp)) {
        Box(Modifier.matchParentSize().clip(shape)
            .background(MaterialTheme.colorScheme.primaryContainer)) {
            image?.let {
                Image(it, stringResource(R.string.wishes_wish_edit_photo_alt),
                    Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
        IconButton(onClick = remove, Modifier.align(Alignment.TopEnd), enabled = enabled) {
            Icon(painterResource(R.drawable.ic_close),
                stringResource(R.string.wishes_wish_edit_remove_photo),
                Modifier.background(MaterialTheme.colorScheme.surface, CircleShape)
                    .padding(5.dp).size(18.dp),
                tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun WishStoredPhotoTile(enabled: Boolean, remove: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Box(Modifier.size(104.dp)) {
        Box(Modifier.matchParentSize().clip(shape)
            .background(MaterialTheme.colorScheme.primaryContainer))
        IconButton(onClick = remove, Modifier.align(Alignment.TopEnd), enabled = enabled) {
            Icon(painterResource(R.drawable.ic_close),
                stringResource(R.string.wishes_wish_edit_remove_photo),
                Modifier.background(MaterialTheme.colorScheme.surface, CircleShape)
                    .padding(5.dp).size(18.dp),
                tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}
