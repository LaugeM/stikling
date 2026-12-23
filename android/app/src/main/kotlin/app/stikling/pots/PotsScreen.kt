package app.stikling.pots

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.FirstRunCard
import app.stikling.Loading
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.pots.LibraryColour
import app.stikling.core.pots.LibraryKind
import app.stikling.core.pots.LibraryMaterial
import app.stikling.core.pots.LibraryPot
import app.stikling.core.pots.LibraryRow
import app.stikling.core.pots.LibraryWatering
import app.stikling.core.pots.PotsLibrary
import app.stikling.core.pots.PotsLibraryForm
import app.stikling.core.pots.deletePrompt
import app.stikling.core.pots.insideWidthCm
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.plants.LocalPhoto
import app.stikling.plants.Meta
import app.stikling.plants.Retry
import app.stikling.plantform.ChipLabel
import app.stikling.plantform.Chips
import app.stikling.plantform.FoldCard
import app.stikling.plantform.FoldRow
import app.stikling.plantform.TextBox
import app.stikling.plantform.Tick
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

/** Saves a form draft as JSON, so what is typed survives a stop by the system. */
private val potSaver = Saver<LibraryPot?, String>(
    save = { pot ->
        pot?.let { p ->
            buildJsonObject {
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
            }.toString()
        }
    },
    restore = { json ->
        json?.let {
            val obj = Json.parseToJsonElement(it) as JsonObject
            fun text(key: String) = obj[key]?.jsonPrimitive?.contentOrNull
            LibraryPot(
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
    },
)

/** The pot library of the collection, under More. */
@Composable
internal fun PotsScreen(collection: CollectionView, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val resources = LocalResources.current
    val language = stringResource(R.string.today_language)
    val model: PotsViewModel = viewModel(factory = PotsViewModel.Factory)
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
    var opened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!opened) model.clearError()
        opened = true
    }
    PotsScreen(app, model, collection, active, language, text, generatedName, onBack)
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
    onBack: () -> Unit,
) {
    val role = if (active?.canEdit == true) CollectionRole.Editor else active?.role ?: CollectionRole.Viewer
    val mayEdit = role == CollectionRole.Editor
    val data = model.data(collection.space)
    var tabName by rememberSaveable { mutableStateOf<String?>(null) }
    val shownTab = remember(data, tabName) {
        tabName?.let { runCatching { LibraryKind.valueOf(it) }.getOrNull() } ?: data?.tab ?: LibraryKind.Inner
    }
    // The form, when one is open. What is typed stays through a turn of the phone and a stop.
    var draft by rememberSaveable(stateSaver = potSaver) { mutableStateOf<LibraryPot?>(null) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var originalJson by rememberSaveable { mutableStateOf<String?>(null) }
    var detailsOpen by rememberSaveable { mutableStateOf(false) }
    var materialPicked by rememberSaveable { mutableStateOf(false) }
    var formErrors by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var removedPhotos by rememberSaveable { mutableStateOf<Set<String>>(emptySet()) }
    // The row whose sheet is open, and whether delete is being confirmed
    var sheetId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    var askingLeave by rememberSaveable { mutableStateOf(false) }

    val families = remember(data, shownTab) { data?.families?.get(shownTab).orEmpty() }
    val names = remember(data, shownTab) { data?.names?.get(shownTab).orEmpty() }
    val sheetRow = remember(data, sheetId) {
        data?.families?.values?.flatten()?.firstOrNull { family -> family.rows.any { it.potId == sheetId } }
            ?.rows?.firstOrNull { it.potId == sheetId }
    }

    val original: RawRecord? = remember(originalJson) {
        originalJson?.let { json ->
            runCatching { RawRecord.read(collection.space, "pots", json) }.getOrNull()
        }
    }

    fun startNew() {
        originalJson = null
        editingId = null
        formErrors = emptyList()
        detailsOpen = false
        materialPicked = false
        removedPhotos = emptySet()
        draft = PotsLibraryForm.newPot(shownTab)
    }

    fun startEdit(row: LibraryRow) {
        // The original record is read when the form opens, so a change from another device is built on
        model.readPot(row.potId) { raw ->
            originalJson = raw?.json
            editingId = row.potId
            formErrors = emptyList()
            detailsOpen = row.pot.hasDetails
            materialPicked = true
            removedPhotos = emptySet()
            draft = row.pot
        }
    }

    fun closeForm() {
        draft = null
        originalJson = null
        editingId = null
        formErrors = emptyList()
        removedPhotos = emptySet()
    }

    fun formChanged(): Boolean {
        val d = draft ?: return false
        val o = original
        if (o == null) return d != PotsLibraryForm.newPot(shownTab)
        return d != LibraryPot.from(o.data)
    }

    fun tryBack() {
        if (draft != null && formChanged()) askingLeave = true else onBack()
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            LinkButton(stringResource(R.string.back), onClick = ::tryBack)
            if (mayEdit && draft == null) {
                val addText = when (shownTab) {
                    LibraryKind.Inner -> stringResource(R.string.pots_add_nursery)
                    LibraryKind.Outer -> stringResource(R.string.pots_add_outer)
                    LibraryKind.Propagation -> stringResource(R.string.pots_add_propagation)
                    LibraryKind.Standalone -> stringResource(R.string.pots_add_standalone)
                }
                LinkButton(addText, onClick = ::startNew)
            }
        }
        Text(stringResource(R.string.pots_title), Modifier.padding(horizontal = 16.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineLarge)
        Text(stringResource(R.string.pots_intro), Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

        val tabLabel = stringResource(R.string.pots_which_to_show)
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).selectableGroup()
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

        model.saveError?.let { error ->
            Message(error, error = true, modifier = Modifier.padding(horizontal = 16.dp))
        }

        when {
            model.failed -> Retry(R.string.plants_failed) { model.load(collection, language, generatedName) }
            data == null -> Loading(Modifier.padding(32.dp))
            draft != null -> {
                PotForm(
                    draft = draft!!,
                    editing = editingId != null,
                    detailsOpen = detailsOpen,
                    materialPicked = materialPicked,
                    errors = formErrors,
                    names = names,
                    text = text,
                    busy = model.busy,
                    onDraft = { draft = it },
                    onDetailsOpen = { detailsOpen = it },
                    onMaterialPicked = { materialPicked = it },
                    onSave = { again ->
                        val d = draft!!
                        val errs = PotsLibraryForm.errors(d)
                        if (errs.isNotEmpty()) {
                            formErrors = errs
                        } else {
                            val id = editingId ?: java.util.UUID.randomUUID().toString()
                            model.save(collection, language, id, d, original, removedPhotos, generatedName) {
                                if (again) {
                                    originalJson = null
                                    editingId = null
                                    formErrors = emptyList()
                                    removedPhotos = emptySet()
                                    draft = d.anotherSize()
                                } else {
                                    closeForm()
                                }
                            }
                        }
                    },
                    onCancel = { closeForm() },
                )
            }
            families.isEmpty() -> {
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
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                    FirstRunCard(emptyTitle, emptyHint)
                }
            }
            else -> {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.widthIn(max = 1240.dp).fillMaxSize(),
                ) {
                    for (family in families) {
                        item(key = "family:${family.name}") {
                            Text(family.name, Modifier.semantics { heading() },
                                style = MaterialTheme.typography.titleLarge)
                        }
                        items(family.rows, key = { it.potId }) { row ->
                            PotRow(app, collection, row, text) {
                                sheetId = row.potId
                                confirmingDelete = false
                            }
                        }
                    }
                }
            }
        }
    }

    // The sheet for one row
    if (sheetRow != null && sheetId != null) {
        PotActionSheet(
            row = sheetRow,
            text = text,
            mayEdit = mayEdit,
            busy = model.busy,
            confirming = confirmingDelete,
            onConfirmDelete = { confirmingDelete = true },
            onCancelDelete = { confirmingDelete = false },
            onAddToShopping = {
                model.addToShopping(collection, language, sheetRow.potId,
                    { raw -> text.generatedName(LibraryPot.from(raw.data)) }, generatedName)
                sheetId = null
            },
            onEdit = {
                sheetId = null
                startEdit(sheetRow)
            },
            onDelete = {
                model.remove(collection, language, sheetRow.potId, generatedName) {
                    sheetId = null
                    confirmingDelete = false
                }
            },
            onClose = { sheetId = null; confirmingDelete = false },
        )
    }

    // Ask before leaving a form with something changed
    if (askingLeave) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { askingLeave = false },
            confirmButton = {
                TextButton({ askingLeave = false; closeForm(); onBack() },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text(stringResource(R.string.plant_form_leave_yes))
                }
            },
            dismissButton = {
                TextButton({ askingLeave = false }) { Text(stringResource(R.string.plant_form_leave_no)) }
            },
            title = { Text(stringResource(R.string.plant_form_leave_title)) },
            text = { Text(stringResource(R.string.plant_form_leave_text)) },
        )
    }
}

/** One row in the list: the cover photo, the size, what the pot is like, and how many are free. */
@Composable
private fun PotRow(
    app: StiklingApplication,
    collection: CollectionView,
    row: LibraryRow,
    text: PotsText,
    onClick: () -> Unit,
) {
    val coverId = row.coverId
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (coverId != null) {
                LocalPhoto(app.media, collection.space, PlantPicture(coverId, null, null),
                    row.family, Modifier.size(64.dp), inRow = true)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(text.sizeText(row.pot), style = MaterialTheme.typography.titleMedium)
                Meta(text.about(row.pot))
                Meta(text.useText(row))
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
    confirming: Boolean,
    onConfirmDelete: () -> Unit,
    onCancelDelete: () -> Unit,
    onAddToShopping: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onClose: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text.sizeText(row.pot), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            if (confirming) {
                val prompt = row.deletePrompt()
                Text(text.deletePrompt(prompt, row.family), Modifier.padding(vertical = 8.dp))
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
    draft: LibraryPot,
    editing: Boolean,
    detailsOpen: Boolean,
    materialPicked: Boolean,
    errors: List<String>,
    names: List<String>,
    text: PotsText,
    busy: Boolean,
    onDraft: (LibraryPot) -> Unit,
    onDetailsOpen: (Boolean) -> Unit,
    onMaterialPicked: (Boolean) -> Unit,
    onSave: (again: Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    val isContainer = draft.isContainer
    val offeredKinds = PotsLibraryForm.kinds(if (editing) draft.kind else null)
    val watering = draft.watering
    val rimMm = draft.rimMm

    fun errorFor(vararg keys: String) = errors.firstOrNull { it in keys }?.let(text::error)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            if (editing) stringResource(if (isContainer) R.string.pots_edit_container else R.string.pots_edit_pot)
            else stringResource(if (isContainer) R.string.pots_add_container else R.string.pots_add_pot),
            Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge,
        )

        // The errors stand at the top as well as at their boxes
        for (error in errors) {
            Message(text.error(error), error = true)
        }

        ChipLabel(stringResource(R.string.pots_what_kind))
        Chips {
            for (kind in offeredKinds) {
                PickChip(text.kindLabel(kind), draft.kind == kind, onClick = {
                    onDraft(draft.pickKind(kind, editing, materialPicked))
                })
            }
        }

        val nameLabel = stringResource(if (isContainer) R.string.pots_name else R.string.pots_name_optional)
        if (names.isNotEmpty()) {
            ChipLabel(stringResource(R.string.pots_names_in_use))
            Chips {
                for (name in names) {
                    PickChip(name, PotsLibraryForm.sameName(name, draft.name), onClick = {
                        onDraft(draft.copy(name = name))
                    })
                }
            }
        }
        TextBox(
            draft.name.orEmpty(),
            { onDraft(draft.copy(name = it.ifEmpty { null })) },
            nameLabel,
            example = stringResource(when (draft.kind) {
                LibraryKind.Propagation -> R.string.pots_container_placeholder
                LibraryKind.Outer -> R.string.pots_outer_placeholder
                LibraryKind.Standalone -> R.string.pots_standalone_placeholder
                LibraryKind.Inner -> R.string.pots_pot_placeholder
            }),
            help = stringResource(if (isContainer) R.string.pots_container_name_hint else R.string.pots_pot_name_hint),
            error = errorFor("PotNeedsNameContainer"),
        )

        ChipLabel(stringResource(R.string.pots_made_of))
        Chips {
            for (material in LibraryMaterial.entries) {
                PickChip(text.materialLabel(material), draft.material == material, onClick = {
                    onMaterialPicked(true)
                    onDraft(draft.pickMaterial(material))
                })
            }
        }

        ChipLabel(stringResource(R.string.pots_colour))
        Chips {
            for (colour in LibraryColour.entries) {
                PickChip(text.colourLabel(colour), draft.colour == colour, onClick = {
                    onDraft(draft.toggleColour(colour))
                })
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                TextBox(
                    text.cmToInput(draft.topCm),
                    { typed -> onDraft(draft.copy(topCm = text.cmFromInput(typed))) },
                    stringResource(R.string.pots_across_top, text.lengthUnit),
                    keyboard = KeyboardType.Number,
                    error = errorFor("PotMeasurement", "PotBottomWider", "PotRimTooWide"),
                )
            }
            Column(Modifier.weight(1f)) {
                TextBox(
                    draft.owned.toString(),
                    { typed ->
                        val count = typed.toIntOrNull()
                        if (count != null) onDraft(draft.copy(owned = count))
                    },
                    stringResource(R.string.pots_how_many),
                    keyboard = KeyboardType.Number,
                    error = errorFor("PotNeedsOne"),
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
                            text.cmToInput(draft.bottomCm),
                            { typed -> onDraft(draft.copy(bottomCm = text.cmFromInput(typed))) },
                            stringResource(R.string.pots_across_bottom, text.lengthUnit),
                            keyboard = KeyboardType.Number,
                            error = errorFor("PotBottomWider"),
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        TextBox(
                            text.cmToInput(draft.heightCm),
                            { typed -> onDraft(draft.copy(heightCm = text.cmFromInput(typed))) },
                            stringResource(R.string.pots_height, text.lengthUnit),
                            keyboard = KeyboardType.Number,
                            error = errorFor("PotMeasurement"),
                        )
                    }
                }
                Hint(stringResource(R.string.pots_measurements_hint))

                if (!isContainer) {
                    TextBox(
                        text.mmToInput(rimMm),
                        { typed -> onDraft(draft.copy(rimMm = text.mmFromInput(typed))) },
                        stringResource(R.string.pots_rim, text.smallUnit),
                        keyboard = KeyboardType.Number,
                        error = errorFor("PotRimTooWide"),
                        help = stringResource(R.string.pots_rim_hint),
                    )
                    val inside = draft.insideWidthCm()
                    if (inside != null) {
                        Hint(stringResource(R.string.pots_inside_result, text.cm(inside)))
                    }

                    Tick(stringResource(R.string.pots_waters_itself), watering != null) { on ->
                        onDraft(draft.selfWatering(on))
                    }
                    if (watering != null) {
                        ChipLabel(stringResource(R.string.pots_how_waters_itself))
                        Chips {
                            for (option in LibraryWatering.entries) {
                                PickChip(text.wateringLabel(option), watering == option, onClick = {
                                    onDraft(draft.pickWatering(option))
                                })
                            }
                        }
                        Hint(stringResource(R.string.pots_watering_hint))
                    }
                }

                TextBox(
                    draft.notes.orEmpty(),
                    { onDraft(draft.copy(notes = it.ifEmpty { null })) },
                    stringResource(R.string.plant_page_notes),
                    lines = 2,
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
