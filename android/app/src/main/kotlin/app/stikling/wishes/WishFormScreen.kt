package app.stikling.wishes

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import app.stikling.core.plants.PlantPicture
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.storage.RecordSpace
import app.stikling.core.wishes.WishError
import app.stikling.core.wishes.WishFallbacks
import app.stikling.core.wishes.WishForm
import app.stikling.core.wishes.WishPriority
import app.stikling.core.wishes.WishScreenRules
import app.stikling.core.wishes.WishSubject
import app.stikling.lowScreen
import app.stikling.photos.AddPhotoButton
import app.stikling.photos.WaitingPhoto
import app.stikling.plantform.Dropdown
import app.stikling.plantform.Group
import app.stikling.plantform.LeaveDialog
import app.stikling.plantform.LocalUnsavedForm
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    @kotlinx.serialization.Transient
    private val units = PlantFormUnits()

    fun toForm(): WishForm {
        val price = priceText.trim().takeIf { it.isNotEmpty() }?.let { text ->
            units.read("pricePaid", text)
        }
        return WishForm(genus, species, cultivar, nameQualifier, priority, nameNote, name, foundAt, notes, price)
    }

    /** The price as it is shown in its box, with a comma for the decimals in Danish. */
    fun shownPrice(danish: Boolean): String {
        val shown = units.shown("pricePaid", toForm().mostToPay)
        return if (danish) shown.replace('.', ',') else shown
    }

    val priceWrong: Boolean get() {
        val text = priceText.trim()
        if (text.isEmpty()) return false
        return units.read("pricePaid", text) == null
    }

    val priceNegative: Boolean get() {
        val price = toForm().mostToPay
        return price != null && price != JsonNull && price.toString().startsWith("-")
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
    val fallbacks = remember(resources) { wishFallbacks(resources) }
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
        suggester = state.names,
        danish = language == "da",
        app = app,
        space = active.space,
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
                SaveButton(state.busy, state.saved, R.string.plant_form_save, canEdit && !photosBusy, save, Modifier.heightIn(min = 48.dp))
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
                danish = danish,
                app = app,
                space = space,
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
                Text(stringResource(R.string.plant_form_failed),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Button(onClick = retry, Modifier.heightIn(min = 48.dp), shape = ControlShape) {
                    Text(stringResource(R.string.plants_retry))
                }
            }
            else -> Loading(Modifier.padding(32.dp))
        }
    }
    if (asking) LeaveDialog(
        hasPhotos = photos.isNotEmpty() || photosBusy,
        leave = { leave(); headed?.invoke() },
        dismiss = { asking = false },
    )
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
    danish: Boolean,
    app: StiklingApplication,
    space: app.stikling.core.storage.RecordSpace,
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
    val focus = LocalFocusManager.current
    var openSure by rememberSaveable {
        mutableStateOf(draft.nameQualifier != null || !draft.nameNote.isNullOrEmpty())
    }
    val errorsFocus = remember { FocusRequester() }
    var seen by rememberSaveable { mutableIntStateOf(state.tries) }

    // The warnings are worked out from what is typed now, for a new wish only
    val warnings = remember(draft, state.plants, state.isNew) {
        if (!state.isNew) emptyList()
        else WishScreenRules.warnings(true, draft.toForm(), state.plants, if (danish) "da" else "en")
    }

    // The price as it is shown, and what is wrong with it
    val priceShown = remember(draft.priceText, danish) { draft.shownPrice(danish) }
    val priceError = when {
        draft.priceWrong -> stringResource(R.string.plant_form_err_not_number)
        state.errors.contains(WishError.NegativePrice) -> stringResource(R.string.wishes_wish_price_negative)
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
                if (!canEdit) Notice(stringResource(R.string.plant_form_not_allowed), Modifier)
                val errorLines = buildList {
                    for (error in state.errors) {
                        add(stringResource(when (error) {
                            WishError.NeedsName -> R.string.wishes_wish_needs_name
                            WishError.QualifierNeedsSpecies -> R.string.wishes_err_qualifier_needs_species
                            WishError.QualifierNeedsGenus -> R.string.wishes_err_qualifier_needs_genus
                            WishError.NegativePrice -> R.string.wishes_wish_price_negative
                        }))
                    }
                    if (draft.priceWrong) add(stringResource(R.string.plant_form_err_not_number))
                }.distinct()
                if (errorLines.isNotEmpty()) {
                    Notice(stringResource(R.string.plant_form_errors),
                        Modifier.focusRequester(errorsFocus).focusable(), errorLines)
                }

                // Which plant
                Group(R.string.wishes_wish_edit_which_plant) {
                    val hasNeedsName = state.errors.contains(WishError.NeedsName)
                    val hasNeedsSpecies = state.errors.contains(WishError.QualifierNeedsSpecies)
                    val hasNeedsGenus = state.errors.contains(WishError.QualifierNeedsGenus)
                    val needsNameText = stringResource(R.string.wishes_wish_needs_name)
                    val needsSpeciesText = stringResource(R.string.wishes_err_qualifier_needs_species)
                    val needsGenusText = stringResource(R.string.wishes_err_qualifier_needs_genus)
                    NameBoxes(
                        genus = draft.genus.orEmpty(),
                        species = draft.species.orEmpty(),
                        cultivar = draft.cultivar.orEmpty(),
                        nameQualifier = draft.nameQualifier,
                        suggester = suggester,
                        errorAt = { key ->
                            when (key) {
                                "genus" -> when {
                                    hasNeedsName -> needsNameText
                                    hasNeedsGenus -> needsGenusText
                                    else -> null
                                }
                                "species" -> if (hasNeedsSpecies) needsSpeciesText else null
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
                        error = priceError,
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
                    WishFormTrouble.NotSaved -> R.string.plant_form_not_saved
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
                if (save != null) {
                    SaveButton(state.busy, state.saved, R.string.plant_form_save,
                        canEdit && !photosBusy, save,
                        Modifier.fillMaxWidth().heightIn(min = 52.dp))
                }
            }
        }
    }
}
