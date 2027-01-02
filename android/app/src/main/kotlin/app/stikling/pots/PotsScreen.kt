package app.stikling.pots

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.FirstRunCard
import app.stikling.LeaveDialog
import app.stikling.Loading
import app.stikling.OutlineButton
import app.stikling.problems.BackButton
import app.stikling.problems.Title
import app.stikling.problems.Muted
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Panel
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.plants.PlantPicture
import app.stikling.core.pots.LibraryColour
import app.stikling.core.pots.LibraryKind
import app.stikling.core.pots.LibraryMaterial
import app.stikling.core.pots.LibraryPot
import app.stikling.core.pots.LibraryRow
import app.stikling.core.pots.LibraryWatering
import app.stikling.core.pots.PotFormDraft
import app.stikling.core.pots.PotFormIssue
import app.stikling.core.pots.PotsLibraryForm
import app.stikling.core.pots.deletePrompt
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.edits.FormQuestion
import app.stikling.edits.NewerVersion
import app.stikling.photos.AddPhoto
import app.stikling.photos.PhotoTarget
import app.stikling.core.pots.PotPictureEdits
import app.stikling.plants.PagePhotos
import app.stikling.plantform.ChipLabel
import app.stikling.plantform.Chips
import app.stikling.plantform.FoldCard
import app.stikling.plantform.FoldRow
import app.stikling.plantform.GuardForm
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.TextBox
import app.stikling.plantform.Tick
import app.stikling.plants.LocalPhoto
import app.stikling.plants.Meta
import app.stikling.plants.Retry
import app.stikling.rememberKeptListState
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.Message
import app.stikling.rooms.PickChip
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private fun potJson(p: LibraryPot) = buildJsonObject {
    put("kind", p.kind.name)
    put("name", p.name?.let(::JsonPrimitive) ?: JsonNull)
    put("material", p.material.name)
    put("colour", p.colour?.name?.let(::JsonPrimitive) ?: JsonNull)
    put("topCm", p.topCm?.let(::JsonPrimitive) ?: JsonNull)
    put("bottomCm", p.bottomCm?.let(::JsonPrimitive) ?: JsonNull)
    put("heightCm", p.heightCm?.let(::JsonPrimitive) ?: JsonNull)
    put("rimMm", p.rimMm?.let(::JsonPrimitive) ?: JsonNull)
    put("owned", p.owned)
    put("watering", p.watering?.name?.let(::JsonPrimitive) ?: JsonNull)
    put("notes", p.notes?.let(::JsonPrimitive) ?: JsonNull)
    put("unknown", JsonObject(p.unknownOptions))
}

private fun readPotJson(obj: JsonObject): LibraryPot {
    fun text(key: String) = obj[key]?.jsonPrimitive?.contentOrNull
    return LibraryPot(
        kind = LibraryKind.valueOf(obj.getValue("kind").jsonPrimitive.content),
        name = text("name"),
        material = LibraryMaterial.valueOf(obj.getValue("material").jsonPrimitive.content),
        colour = text("colour")?.let(LibraryColour::valueOf),
        topCm = text("topCm"),
        bottomCm = text("bottomCm"),
        heightCm = text("heightCm"),
        rimMm = text("rimMm"),
        owned = obj.getValue("owned").jsonPrimitive.int,
        watering = text("watering")?.let(LibraryWatering::valueOf),
        notes = text("notes"),
        unknownOptions = (obj["unknown"] as? JsonObject)?.mapValues { it.value as JsonPrimitive } ?: emptyMap(),
    )
}

/** Saves the form, its stable id and every number box as text, so a stop by the system loses nothing. */
private val potSaver = Saver<PotFormDraft?, String>(
    save = { draft ->
        draft?.let { d ->
            buildJsonObject {
                put("id", d.id)
                put("isNew", d.isNew)
                put("opened", potJson(d.opened))
                put("values", potJson(d.values))
                put("typed", JsonObject(d.typed.mapValues { JsonPrimitive(it.value) }))
            }.toString()
        }
    },
    restore = { json ->
        runCatching {
            val obj = Json.parseToJsonElement(json) as JsonObject
            PotFormDraft(
                id = obj.getValue("id").jsonPrimitive.content,
                isNew = obj.getValue("isNew").jsonPrimitive.content.toBoolean(),
                opened = readPotJson(obj.getValue("opened") as JsonObject),
                values = readPotJson(obj.getValue("values") as JsonObject),
                typed = (obj["typed"] as? JsonObject)?.mapValues {
                    it.value.jsonPrimitive.contentOrNull.orEmpty()
                }.orEmpty(),
            )
        }.getOrNull()
    },
)

private val potErrorSaver = Saver<List<PotFormIssue>, ArrayList<String>>(
    save = { errors -> ArrayList(errors.map { "${it.field}:${it.key}" }) },
    restore = { saved -> saved.map { PotFormIssue(it.substringBefore(':'), it.substringAfter(':')) } },
)

internal fun potsViewModelKey(space: RecordSpace) = "pots|${space.owner.name}|${space.id}"

/** The pot library of the collection, under More. */
@Composable
internal fun PotsScreen(collection: CollectionView, onBack: () -> Unit, shownId: String? = null, backLabel: Int = R.string.back) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val resources = LocalResources.current
    val language = stringResource(R.string.today_language)
    val model: PotsViewModel = viewModel(
        key = potsViewModelKey(collection.space),
        factory = PotsViewModel.Factory,
    )
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val active = sync.active?.takeIf { it.space == collection.space }
    val danish = language.startsWith("da")
    val data = model.data(collection.space)
    val text = remember(resources, danish, data?.inches == true) {
        PotsText(resources, danish, data?.inches == true)
    }
    val generatedName: (LibraryPot) -> String = remember(text) { { pot -> text.generatedName(pot) } }
    LaunchedEffect(collection, active, language) {
        model.load(collection, language, generatedName)
    }
    var opened by rememberSaveable(collection.space.id) { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!opened) model.clearError()
        opened = true
    }
    PotsScreen(app, model, collection, active, language, text, generatedName, shownId, backLabel, onBack)
}

@Composable
internal fun PotsScreen(
    app: StiklingApplication,
    model: PotsViewModel,
    collection: CollectionView,
    active: ActiveRecords?,
    language: String,
    text: PotsText,
    generatedName: (LibraryPot) -> String,
    /** The pot a search hit leads to. Its tab is shown, and the list scrolls to it once. */
    shownId: String? = null,
    backLabel: Int = R.string.back,
    onBack: () -> Unit,
) {
    val resources = LocalResources.current
    val role = if (active?.canEdit == true) CollectionRole.Editor else active?.role ?: CollectionRole.Viewer
    val mayEdit = role == CollectionRole.Editor
    val data = model.data(collection.space)
    val saveFailed = model.saveError(collection.space)
    var tabName by rememberSaveable(collection.space.id) { mutableStateOf<String?>(null) }
    val shownTab = remember(data, tabName) {
        tabName?.let { runCatching { LibraryKind.valueOf(it) }.getOrNull() } ?: data?.tab ?: LibraryKind.Inner
    }
    // The form, when one is open. What is typed stays through a turn of the phone and a stop.
    var draft by rememberSaveable(collection.space.id, stateSaver = potSaver) { mutableStateOf<PotFormDraft?>(null) }
    var originalJson by rememberSaveable(collection.space.id) { mutableStateOf<String?>(null) }
    var detailsOpen by rememberSaveable(collection.space.id) { mutableStateOf(false) }
    var materialPicked by rememberSaveable(collection.space.id) { mutableStateOf(false) }
    var formErrors by rememberSaveable(collection.space.id, stateSaver = potErrorSaver) { mutableStateOf<List<PotFormIssue>>(emptyList()) }
    var removedPhotos by rememberSaveable(collection.space.id) { mutableStateOf<List<String>>(emptyList()) }
    val photoState by app.photos.state.collectAsStateWithLifecycle()
    val formId = rememberSaveable(collection.space.id, draft?.id) { java.util.UUID.randomUUID().toString() }
    val target = PhotoTarget(collection.space, SubjectType.Pot, formId, draft = true)
    LaunchedEffect(draft?.id) { if (draft != null) app.photos.load() }
    val waiting = photoState.waiting.orEmpty().filter { it.draft == formId }
    val hasPhotos = waiting.isNotEmpty() || target in photoState.busy || target in photoState.later ||
        (photoState.waiting == null && LocalUnsavedForms.current?.hasPhotos(formId) == true)
    var viewerId by rememberSaveable(collection.space.id) { mutableStateOf<String?>(null) }
    // Kept by photo id (never page number), also while an editor replaces the viewer.
    var viewerPhoto by rememberSaveable(collection.space.id, viewerId) { mutableStateOf<String?>(null) }
    var pictureFormJson by rememberSaveable(collection.space.id) { mutableStateOf<String?>(null) }
    val pictureForm = remember(pictureFormJson) { pictureFormJson?.let { Json.decodeFromString<PotPictureForm>(it) } }
    var fitOpen by rememberSaveable(collection.space.id) { mutableStateOf(false) }
    var fitStart by rememberSaveable(collection.space.id) { mutableStateOf<String?>(null) }
    fun rowFor(id: String?): LibraryRow? {
        if (id == null) return null
        return data?.families?.values?.firstNotNullOfOrNull { families ->
            families.firstNotNullOfOrNull { family -> family.rows.firstOrNull { it.potId == id } }
        }
    }
    var hadPhotos by rememberSaveable(collection.space.id) { mutableStateOf(false) }
    // The row whose sheet is open, and whether delete is being confirmed
    var sheetId by rememberSaveable(collection.space.id) { mutableStateOf<String?>(null) }
    var confirmingDelete by rememberSaveable(collection.space.id) { mutableStateOf(false) }
    var askingLeave by rememberSaveable(collection.space.id) { mutableStateOf(false) }

    val families = remember(data, shownTab) { data?.families?.get(shownTab).orEmpty() }
    val formNames = remember(data, draft?.kind) {
        draft?.kind?.let { kind -> data?.names?.get(kind).orEmpty() }.orEmpty()
    }
    val sheetFamily = remember(data, sheetId) {
        data?.families?.values?.flatten()?.firstOrNull { family -> family.rows.any { it.potId == sheetId } }
    }
    val sheetRow = remember(sheetFamily, sheetId) {
        sheetFamily?.rows?.firstOrNull { it.potId == sheetId }
    }

    val original: RawRecord? = remember(originalJson) {
        originalJson?.let { json ->
            runCatching { RawRecord.read(collection.space, "pots", json) }.getOrNull()
        }
    }

    fun showErrors(errs: List<PotFormIssue>) {
        formErrors = errs
        if (errs.any { it.field in setOf("bottomCm", "heightCm", "rimMm") }) detailsOpen = true
    }

    fun startNew() {
        hadPhotos = false
        model.clearError()
        originalJson = null
        formErrors = emptyList()
        detailsOpen = false
        materialPicked = false
        removedPhotos = emptyList()
        draft = PotFormDraft.new(java.util.UUID.randomUUID().toString(), PotsLibraryForm.newPot(shownTab))
    }

    fun startEdit(row: LibraryRow) {
        // The original record is read when the form opens, so a change from another device is built on
        model.readPot(collection, row.potId)
    }

    fun resetForm() {
        model.clearError()
        model.question.clear()
        draft = null
        originalJson = null
        formErrors = emptyList()
        removedPhotos = emptyList()
    }

    fun closeForm() {
        if (draft != null) app.photos.drop(target)
        resetForm()
    }

    fun formChanged(): Boolean {
        val d = draft ?: return false
        return d.values != d.opened || d.typed.isNotEmpty() || removedPhotos.isNotEmpty() || hasPhotos
    }

    fun tryBack() {
        if (model.busy) return
        when {
            draft == null -> onBack()
            formChanged() -> askingLeave = true
            else -> {
                closeForm()
                if (active != null && !mayEdit) onBack()
            }
        }
    }

    // The same pot can be open under More and from a search, each with its own form
    val opening = rememberSaveable { java.util.UUID.randomUUID().toString() }
    draft?.id?.let { id -> LaunchedEffect(id) { model.question.opened("$opening|$id") } }
    draft?.let { d ->
        // A form whose save has ended is not unsaved, though it closes only a moment later
        val unsaved = model.savedForm?.first != d.id && (formChanged() || model.busy)
        GuardForm(formId, collection.space.id, makes = SubjectType.Pot, unsaved = unsaved, photos = hasPhotos, leave = ::closeForm,
            saving = model.busy)
    }
    BackHandler(enabled = draft != null || model.busy, onBack = ::tryBack)
    LaunchedEffect(active) {
        if (active != null && !active.canEdit) {
            // Losing a role is not a choice to discard the person's draft or camera import.
            sheetId = null
            confirmingDelete = false
            fitOpen = false
            if (pictureForm == null) viewerId = null
            if (draft == null && pictureForm == null) onBack()
        }
    }
    // The result of a save is kept in the view model, so a turn of the phone during the save
    // can't leave the new screen with a form that saves again under the id of a stored pot.
    LaunchedEffect(model.savedForm) {
        val saved = model.savedForm ?: return@LaunchedEffect
        model.clearSavedForm()
        val d = draft
        if (d != null && d.id == saved.first) {
            tabName = d.kind.name
            model.saveTab(d.kind.name)
            if (saved.second) {
                hadPhotos = false
                originalJson = null
                formErrors = emptyList()
                removedPhotos = emptyList()
                // The material carries over, so picking another kind leaves it, as on the web
                materialPicked = true
                draft = d.anotherSize(java.util.UUID.randomUUID().toString())
            } else {
                resetForm()
            }
        }
    }
    LaunchedEffect(model.removedId) {
        val id = model.removedId ?: return@LaunchedEffect
        model.clearRemovedId()
        if (sheetId == id) {
            sheetId = null
            confirmingDelete = false
        }
    }
    LaunchedEffect(model.potRead) {
        val read = model.potRead ?: return@LaunchedEffect
        model.clearPotRead()
        // The collection can have been changed while the record was read
        if (mayEdit && draft == null && read.space == collection.space) {
            val id = read.id
            val raw = read.record
            if (raw == null) {
                model.reportGone(collection.space)
                model.load(collection, language, generatedName)
            } else {
                try {
                    val opened = LibraryPot.from(raw.data)
                    originalJson = raw.json
                    formErrors = emptyList()
                    detailsOpen = opened.hasDetails
                    materialPicked = true
                    removedPhotos = emptyList()
                    hadPhotos = data?.families?.values.orEmpty().flatten().any { family -> family.rows.any { it.potId == id && it.photos.isNotEmpty() } }
                    draft = PotFormDraft.edit(id, opened)
                } catch (error: Exception) {
                    model.reportReadError(collection.space)
                }
            }
        }
    }
    // A sheet whose row is gone is closed, and the page says why. While a delete from here runs,
    // the row can be gone before the delete has ended, so that waits for it.
    LaunchedEffect(data, sheetId, model.busy) {
        if (sheetId != null && data != null && sheetRow == null && !model.busy) {
            sheetId = null
            confirmingDelete = false
            model.reportGone(collection.space)
        }
    }

    val readFailed = model.readError(collection.space)
    val gone = model.goneError(collection.space)
    val list = rememberKeptListState(collection.space.id, ready = data != null && !model.failed)
    LaunchedEffect(saveFailed, readFailed, gone, sheetRow == null) {
        // To the tabs, which the message stands under. Further down the list it isn't composed.
        if ((saveFailed || readFailed || gone) && sheetRow == null && draft == null) list.animateScrollToItem(3)
    }
    // What the form says when its save didn't get through
    val formFailure = model.mergeProblem(collection.space)?.joinToString(" ") { text.error(it) } ?: when {
        gone -> stringResource(if (draft?.isContainer == true) R.string.pots_container_deleted else R.string.pots_pot_deleted)
        saveFailed -> stringResource(R.string.act_save_failed)
        else -> null
    }

    // Saved, so a turn of the phone doesn't move the reader back to the pot
    var found by rememberSaveable(collection.space.id) { mutableStateOf(false) }
    LaunchedEffect(data, shownId) {
        if (found || shownId == null || data == null) return@LaunchedEffect
        val kind = data.families.entries
            .firstOrNull { (_, list) -> list.any { family -> family.rows.any { it.potId == shownId } } }
            ?.key ?: return@LaunchedEffect
        tabName = kind.name
    }
    LaunchedEffect(families, shownId) {
        if (found || shownId == null) return@LaunchedEffect
        // The buttons, the title, the intro and the tabs, then each family's heading and rows
        var index = 4
        for (family in families) {
            val row = family.rows.indexOfFirst { it.potId == shownId }
            if (row >= 0) {
                // The heading is the pot's name, so it comes along when the pot fits on the screen under it
                list.scrollToItem(index)
                val layout = list.layoutInfo
                val fits = layout.visibleItemsInfo.any {
                    it.key == shownId && it.offset + it.size <= layout.viewportEndOffset
                }
                if (!fits) list.scrollToItem(index + 1 + row)
                found = true
                break
            }
            index += 1 + family.rows.size
        }
    }
    // The pot is filled for a moment, as on the web. It stays filled for someone who has turned animations off.
    val glow = remember { Animatable(if (found && ValueAnimator.areAnimatorsEnabled()) 0f else 1f) }
    LaunchedEffect(found) {
        if (found && ValueAnimator.areAnimatorsEnabled()) glow.animateTo(0f, tween(2_000, easing = LinearOutSlowInEasing))
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        if (!mayEdit) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BackButton(stringResource(backLabel), ::tryBack)
                if (active == null) Loading(Modifier.padding(16.dp))
                else {
                    Title(stringResource(R.string.pots_access_title))
                    if (draft != null) Muted(stringResource(R.string.pots_draft_held))
                }
            }
        } else if (draft != null) {
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LinkButton(stringResource(R.string.back), onClick = ::tryBack)
            }
            PotForm(
                draft = draft!!,
                question = model.question,
                goneNote = if (hadPhotos) stringResource(R.string.newer_gone_photos) else null,
                onLeave = ::closeForm,
                editing = !draft!!.isNew,
                detailsOpen = detailsOpen,
                materialPicked = materialPicked,
                errors = formErrors,
                names = formNames,
                text = text,
                busy = model.busy,
                failure = formFailure,
                photos = {
                    val row = rowFor(draft?.id)
                    val kept = row?.keptPhotos.orEmpty()
                    PotFormPhotos(app, collection, target, row?.photos.orEmpty().filter { it in kept || it !in removedPhotos },
                        kept, waiting, model.busy, remove = { removedPhotos = removedPhotos + it })
                },
                onDraft = { draft = it },
                onDetailsOpen = { detailsOpen = it },
                onMaterialPicked = { materialPicked = it },
                onSave = { again ->
                    val d = draft!!
                    val errs = d.errors(text.inches)
                    if (errs.isNotEmpty()) {
                        model.question.hide()
                        showErrors(errs)
                    } else {
                        formErrors = emptyList()
                        // Only a form with incoming pictures needs the inbox and its media lock.
                        val pending = target.takeIf { hasPhotos || photoState.waiting == null || photoState.readFailed }
                        model.save(collection, language, d.id, d.values, original, removedPhotos.toSet(),
                            generatedName, again, pending)
                    }
                },
                onCancel = ::tryBack,
            )
        } else {
            LazyColumn(
                state = list,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.widthIn(max = 1240.dp).fillMaxSize(),
            ) {
                item { BackButton(stringResource(backLabel), ::tryBack) }
                item { Title(stringResource(R.string.pots_title)) }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Muted(stringResource(R.string.pots_intro))
                        if (mayEdit) {
                            val add = when (shownTab) {
                                LibraryKind.Inner -> R.string.pots_add_nursery
                                LibraryKind.Outer -> R.string.pots_add_outer
                                LibraryKind.Propagation -> R.string.pots_add_propagation
                                LibraryKind.Standalone -> R.string.pots_add_standalone
                            }
                            PrimaryButton(stringResource(add), !model.busy, ::startNew)
                            if (data?.offersFit == true) LinkButton(stringResource(R.string.pots_pot_fit_link),
                                onClick = { fitStart = null; fitOpen = true })
                        }
                    }
                }
                item {
                    val tabLabel = stringResource(R.string.pots_which_to_show)
                    FlowRow(Modifier.fillMaxWidth().selectableGroup()
                        .semantics { contentDescription = tabLabel },
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (kind in LibraryKind.entries) {
                            PickChip(text.tab(kind), shownTab == kind, onClick = {
                                tabName = kind.name
                                model.saveTab(kind.name)
                            })
                        }
                    }
                }
                if ((saveFailed || readFailed || gone) && sheetRow == null) {
                    item {
                        Message(
                            stringResource(when {
                                readFailed -> R.string.pots_open_failed
                                gone -> R.string.pots_gone
                                else -> R.string.act_save_failed
                            }),
                            error = true,
                        )
                    }
                }
                when {
                    model.failed -> item {
                        Retry(R.string.pots_load_failed) { model.load(collection, language, generatedName) }
                    }
                    data == null -> item { Loading(Modifier.padding(32.dp)) }
                    families.isEmpty() -> item {
                        val emptyTitle = when (shownTab) {
                            LibraryKind.Inner -> stringResource(R.string.pots_empty_nursery)
                            LibraryKind.Outer -> stringResource(R.string.pots_empty_outer)
                            LibraryKind.Propagation -> stringResource(R.string.pots_empty_propagation)
                            LibraryKind.Standalone -> stringResource(R.string.pots_empty_standalone)
                        }
                        val emptyHint = when (shownTab) {
                            LibraryKind.Inner -> stringResource(R.string.pots_hint_nursery)
                            LibraryKind.Outer -> stringResource(R.string.pots_hint_outer)
                            LibraryKind.Propagation -> stringResource(R.string.pots_hint_propagation)
                            LibraryKind.Standalone -> stringResource(R.string.pots_hint_standalone)
                        }
                        FirstRunCard(emptyTitle, emptyHint)
                    }
                    else -> {
                        for (family in families) {
                            item(key = "family:${family.name}") {
                                Text(family.name, Modifier.semantics { heading() },
                                    style = MaterialTheme.typography.titleLarge)
                            }
                            items(family.rows, key = { it.potId }) { row ->
                                PotRow(app, collection, row, text, glow.takeIf { row.potId == shownId }, { viewerId = row.potId }) {
                                    model.clearError()
                                    sheetId = row.potId
                                    confirmingDelete = false
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (mayEdit && fitOpen && data != null) PotFitSheet(data, fitStart) { fitOpen = false }
    val viewing = rowFor(viewerId)
    if (pictureForm != null) {
        val pages = remember(collection.space) { PagePhotos(app.media, collection.space) { app.sync.fetchFullPhoto(collection.space, it) } }
        val picture = rowFor(pictureForm.pot)?.pictures?.get(pictureForm.photo)
        LaunchedEffect(model.savedPicture, pictureForm.key) {
            if (model.savedPicture == pictureForm.key) pictureFormJson = null
        }
        PotPictureEditor(pictureForm, picture, pages, canEdit = active?.canEdit,
            gone = (data != null && picture == null) || model.goneError(collection.space),
            failed = saveFailed, busy = model.busy, question = model.pictureQuestion, close = { pictureFormJson = null }) { typed ->
            model.savePicture(collection, language, pictureForm.pot, pictureForm.photo, pictureForm.key, pictureForm.opened, typed, generatedName)
        }
    } else if (mayEdit && viewing != null && viewing.photos.isNotEmpty()) {
        PotPhotoViewer(app, collection, viewing, model.busy, saveFailed, viewerPhoto, { viewerPhoto = it },
            cover = { model.changePhoto(collection, language, viewing.potId, it, generatedName, remove = false) },
            remove = { model.changePhoto(collection, language, viewing.potId, it, generatedName, remove = true) },
            edit = { picture, frame ->
                viewerPhoto = picture.id
                val openedFields = if (frame) PotPictureEdits.frame(picture.crop) else PotPictureEdits.caption(picture.description)
                val form = PotPictureForm(viewing.potId, picture.id, viewing.family, openedFields)
                model.openPicture(form.key)
                pictureFormJson = Json.encodeToString(form)
            }, close = { viewerId = null; model.clearError() })
    } else if (viewerId != null && data != null) {
        LaunchedEffect(viewerId) { viewerId = null }
    }

    // The sheet for one row
    if (mayEdit && sheetRow != null && sheetId != null) {
        PotActionSheet(
            row = sheetRow,
            text = text,
            mayEdit = mayEdit,
            busy = model.busy,
            failed = saveFailed,
            confirming = confirmingDelete,
            photoActions = {
                if (sheetRow.photos.isNotEmpty()) {
                    TextButton(onClick = { sheetId = null; viewerId = sheetRow.potId }) {
                        Text(stringResource(R.string.pots_photos_of, text.displayName(sheetRow)))
                    }
                }
                AddPhoto(PhotoTarget(collection.space, SubjectType.Pot, sheetRow.potId))
                if (sheetRow.offersFit) {
                    TextButton(onClick = { fitStart = sheetRow.potId; sheetId = null; fitOpen = true }) {
                        Text(stringResource(R.string.pots_pot_fit_link))
                    }
                }
            },
            onConfirmDelete = { confirmingDelete = true },
            onCancelDelete = { confirmingDelete = false },
            onAddToShopping = {
                model.addToShopping(collection, language, sheetRow.potId,
                    { raw -> text.generatedName(LibraryPot.from(raw.data)) }, generatedName)
            },
            onEdit = {
                model.clearError()
                sheetId = null
                startEdit(sheetRow)
            },
            onDelete = {
                model.remove(collection, language, sheetRow.potId, generatedName)
            },
            onClose = { model.clearError(); sheetId = null; confirmingDelete = false },
        )
    }

    // Ask before leaving a form with something changed
    if (askingLeave) LeaveDialog(photos = hasPhotos, stay = { askingLeave = false }) {
        askingLeave = false
        closeForm()
        if (active != null && !mayEdit) onBack()
    }
}

/** One row in the list: the cover photo, the size, what the pot is like, and how many are free. */
@Composable
private fun PotRow(
    app: StiklingApplication,
    collection: CollectionView,
    row: LibraryRow,
    text: PotsText,
    /** How strongly it is filled, for the pot a search hit led here for. */
    glow: Animatable<Float, AnimationVector1D>?,
    viewPhotos: () -> Unit,
    onClick: () -> Unit,
) {
    val coverId = row.coverId
    val highlight = MaterialTheme.colorScheme.primary
    Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
        .clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp)
        .semantics { if (glow != null) selected = true }
        .drawWithContent {
            drawContent()
            if (glow != null) drawRect(highlight.copy(alpha = .14f * glow.value))
        }) {
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (coverId != null) {
                    LocalPhoto(app.media, collection.space, row.pictures[coverId] ?: PlantPicture(coverId, null, null),
                        row.family, Modifier.size(64.dp).clickable(
                            onClickLabel = stringResource(R.string.pots_photos_of, text.displayName(row)), onClick = viewPhotos),
                        revision = collection.revision)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(text.sizeText(row.pot), style = MaterialTheme.typography.titleMedium)
                    Meta(text.about(row.pot))
                    Meta(text.useText(row))
                }
            }
        }
    }
}

/** The sheet of actions for one pot: shopping list, edit, delete. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PotActionSheet(
    row: LibraryRow,
    text: PotsText,
    mayEdit: Boolean,
    busy: Boolean,
    failed: Boolean,
    confirming: Boolean,
    photoActions: @Composable () -> Unit,
    onConfirmDelete: () -> Unit,
    onCancelDelete: () -> Unit,
    onAddToShopping: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onClose: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text.sizeText(row.pot), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            if (failed) {
                Message(stringResource(R.string.act_save_failed), error = true,
                    modifier = Modifier.padding(vertical = 8.dp))
            }
            if (confirming) {
                val prompt = row.deletePrompt()
                Text(text.deletePrompt(prompt, text.displayName(row)), Modifier.padding(vertical = 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDelete, enabled = !busy,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                        Text(stringResource(R.string.plant_actions_delete_yes))
                    }
                    TextButton(onClick = onCancelDelete, enabled = !busy) {
                        Text(stringResource(R.string.plant_actions_cancel))
                    }
                }
            } else {
                photoActions()
                if (row.onShoppingList) {
                    Text(stringResource(R.string.pots_pot_on_list),
                        Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyLarge)
                } else if (mayEdit) {
                    TextButton(onClick = onAddToShopping, enabled = !busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.pots_pot_add_to_list))
                    }
                }
                if (mayEdit) {
                    TextButton(onClick = onEdit, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.rooms_edit))
                    }
                    TextButton(onClick = onConfirmDelete,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                        Text(stringResource(R.string.ci_delete))
                    }
                }
            }
        }
    }
}

/** The form for a new pot and for editing one. */
@Composable
private fun PotForm(
    draft: PotFormDraft,
    question: FormQuestion,
    goneNote: String?,
    onLeave: () -> Unit,
    editing: Boolean,
    detailsOpen: Boolean,
    materialPicked: Boolean,
    errors: List<PotFormIssue>,
    names: List<String>,
    text: PotsText,
    busy: Boolean,
    failure: String?,
    photos: @Composable () -> Unit,
    onDraft: (PotFormDraft) -> Unit,
    onDetailsOpen: (Boolean) -> Unit,
    onMaterialPicked: (Boolean) -> Unit,
    onSave: (again: Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    val isContainer = draft.isContainer
    val offeredKinds = PotsLibraryForm.kinds(if (editing) draft.kind else null)
    val watering = draft.watering
    val kindGroupLabel = stringResource(R.string.pots_what_kind_of_pot)
    val materialGroupLabel = stringResource(R.string.pots_made_of_label)
    val colourGroupLabel = stringResource(R.string.pots_colour_label)

    fun errorFor(field: String, vararg keys: String): String? {
        if (draft.isWrong(field, text.inches)) return text.error("NotANumber")
        return errors.firstOrNull { it.field == field && it.key in keys }?.let { text.error(it.key) }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            if (editing) stringResource(if (isContainer) R.string.pots_edit_container else R.string.pots_edit_pot)
            else stringResource(if (isContainer) R.string.pots_add_container else R.string.pots_add_pot),
            Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge,
        )

        // The errors stand at the top as well as at their boxes
        for (issue in errors) {
            Message(text.error(issue.key), error = true)
        }

        ChipLabel(stringResource(R.string.pots_what_kind))
        Box(Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = kindGroupLabel }) {
            Chips {
                for (kind in offeredKinds) {
                    PickChip(text.kindLabel(kind), draft.kind == kind, onClick = {
                        onDraft(draft.pickKind(kind, editing, materialPicked))
                    }, enabled = !busy)
                }
            }
        }

        val nameLabel = stringResource(if (isContainer) R.string.pots_name else R.string.pots_name_optional)
        if (names.isNotEmpty()) {
            ChipLabel(stringResource(R.string.pots_names_in_use))
            Chips {
                for (name in names) {
                    PickChip(name, PotsLibraryForm.sameName(name, draft.name), onClick = {
                        onDraft(draft.update { it.copy(name = name) })
                    }, enabled = !busy)
                }
            }
        }
        TextBox(
            draft.name.orEmpty(),
            { typed -> onDraft(draft.update { it.copy(name = typed.ifEmpty { null }) }) },
            nameLabel,
            example = stringResource(when (draft.kind) {
                LibraryKind.Propagation -> R.string.pots_container_placeholder
                LibraryKind.Outer -> R.string.pots_outer_placeholder
                LibraryKind.Standalone -> R.string.pots_standalone_placeholder
                LibraryKind.Inner -> R.string.pots_pot_placeholder
            }),
            help = stringResource(if (isContainer) R.string.pots_container_name_hint else R.string.pots_pot_name_hint),
            error = errorFor("name", "PotNeedsNameContainer"),
            enabled = !busy,
        )

        photos()
        ChipLabel(stringResource(R.string.pots_made_of))
        Box(Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = materialGroupLabel }) {
            Chips {
                for (material in LibraryMaterial.entries) {
                    PickChip(text.materialLabel(material), draft.material == material, onClick = {
                        onMaterialPicked(true)
                        onDraft(draft.pickMaterial(material))
                    }, enabled = !busy)
                }
            }
        }

        ChipLabel(stringResource(R.string.pots_colour))
        Box(Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = colourGroupLabel }) {
            Chips {
                for (colour in LibraryColour.entries) {
                    PickChip(text.colourLabel(colour), draft.colour == colour, onClick = {
                        onDraft(draft.toggleColour(colour))
                    }, enabled = !busy)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                TextBox(
                    text.box(draft, "topCm"),
                    { typed -> onDraft(draft.number("topCm", typed, text.inches)) },
                    stringResource(R.string.pots_across_top, text.lengthUnit),
                    keyboard = KeyboardType.Decimal,
                    error = errorFor("topCm", "PotMeasurement", "PotBottomWider", "PotRimTooWide"),
                    enabled = !busy,
                )
            }
            Column(Modifier.weight(1f)) {
                TextBox(
                    text.box(draft, "owned"),
                    { typed -> onDraft(draft.number("owned", typed, text.inches)) },
                    stringResource(R.string.pots_how_many),
                    keyboard = KeyboardType.Number,
                    error = errorFor("owned", "PotNeedsOne"),
                    enabled = !busy,
                )
            }
        }

        FoldCard {
            FoldRow(
                stringResource(R.string.pots_more_measurements),
                summary = "",
                open = detailsOpen,
                toggle = { onDetailsOpen(!detailsOpen) },
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        TextBox(
                            text.box(draft, "bottomCm"),
                            { typed -> onDraft(draft.number("bottomCm", typed, text.inches)) },
                            stringResource(R.string.pots_across_bottom, text.lengthUnit),
                            keyboard = KeyboardType.Decimal,
                            error = errorFor("bottomCm", "PotMeasurement", "PotBottomWider"),
                            enabled = !busy,
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        TextBox(
                            text.box(draft, "heightCm"),
                            { typed -> onDraft(draft.number("heightCm", typed, text.inches)) },
                            stringResource(R.string.pots_height, text.lengthUnit),
                            keyboard = KeyboardType.Decimal,
                            error = errorFor("heightCm", "PotMeasurement"),
                            enabled = !busy,
                        )
                    }
                }
                Hint(stringResource(R.string.pots_measurements_hint))

                if (!isContainer) {
                    TextBox(
                        text.box(draft, "rimMm"),
                        { typed -> onDraft(draft.number("rimMm", typed, text.inches)) },
                        stringResource(R.string.pots_rim, text.smallUnit),
                        keyboard = KeyboardType.Decimal,
                        error = errorFor("rimMm", "PotMeasurement", "PotRimTooWide"),
                        help = stringResource(R.string.pots_rim_hint),
                        enabled = !busy,
                    )
                    val inside = draft.insideWidthCm()
                    if (inside != null) {
                        Hint(stringResource(R.string.pots_inside_result, text.cm(inside)))
                    }

                    Tick(stringResource(R.string.pots_waters_itself), watering != null, enabled = !busy) { on ->
                        onDraft(draft.selfWatering(on))
                    }
                    if (watering != null) {
                        ChipLabel(stringResource(R.string.pots_how_waters_itself))
                        Chips {
                            for (option in LibraryWatering.entries) {
                                PickChip(text.wateringLabel(option), watering == option, onClick = {
                                    onDraft(draft.pickWatering(option))
                                }, enabled = !busy)
                            }
                        }
                        Hint(stringResource(R.string.pots_watering_hint))
                        WickGuideLink()
                    }
                }

                TextBox(
                    draft.notes.orEmpty(),
                    { typed -> onDraft(draft.update { it.copy(notes = typed.ifEmpty { null }) }) },
                    stringResource(R.string.plant_page_notes),
                    lines = 2,
                    enabled = !busy,
                )
            }
        }

        // By the buttons, where the save was asked for, and scrolled to
        if (failure != null) {
            val shown = remember { BringIntoViewRequester() }
            LaunchedEffect(failure) { shown.bringIntoView() }
            Message(failure, error = true, modifier = Modifier.bringIntoViewRequester(shown))
        }

        NewerVersion(question, remember(text, isContainer) { PotFormWords(text, isContainer) }, enabled = !busy,
            onBringBack = { onSave(false) }, onLeave = onLeave, goneNote = goneNote)

        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onSave(false) },
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(
                    if (editing) R.string.plant_form_save
                    else if (isContainer) R.string.pots_submit_add_container
                    else R.string.pots_submit_add_pot
                ))
            }
            if (!editing) {
                OutlineButton(
                    stringResource(R.string.pots_save_and_another),
                    onClick = { onSave(true) },
                    enabled = !busy,
                )
            }
            TextButton(onClick = onCancel, enabled = !busy) {
                Text(stringResource(R.string.plant_actions_cancel))
            }
        }
    }
}
