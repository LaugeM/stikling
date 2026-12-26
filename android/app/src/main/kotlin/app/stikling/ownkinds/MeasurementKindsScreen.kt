package app.stikling.ownkinds

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.CollectionView
import app.stikling.LeaveDialog
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.storage.RecordSpace
import app.stikling.edits.NewerVersion
import app.stikling.plantform.GuardForm
import app.stikling.rememberKeptListState
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.MainButton
import app.stikling.rooms.Message
import app.stikling.rooms.PickChip
import app.stikling.rooms.PlaceSheet

private val PageWidth = 600.dp

internal fun measurementKindsViewModelKey(space: RecordSpace) = "own-measure-kinds|${space.owner.name}|${space.id}"

/** The person's own kinds of measurement, under More. Only for one who may edit the collection. */
@Composable
internal fun MeasurementKindsScreen(collection: CollectionView, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val resources = LocalResources.current
    val language = stringResource(R.string.today_language)
    val danish = language == "da"
    val model: OwnKindsViewModel = viewModel(
        key = measurementKindsViewModelKey(collection.space),
        factory = OwnKindsViewModel.Factory,
    )
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val active = sync.active?.takeIf { it.space == collection.space }
    LaunchedEffect(collection, active, danish) {
        model.load(collection, danish)
    }
    MeasurementKindsScreen(model, collection, active?.canEdit == true, danish, onBack)
}

@Composable
internal fun MeasurementKindsScreen(
    model: OwnKindsViewModel,
    collection: CollectionView,
    canEdit: Boolean,
    danish: Boolean,
    onBack: () -> Unit,
) {
    val resources = LocalResources.current
    val data = model.data(collection.space)
    val measureKinds = data?.measureKinds.orEmpty()

    // The sheet's state, kept through a turn of the phone
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var originalName by rememberSaveable { mutableStateOf("") }
    var isLength by rememberSaveable { mutableStateOf(true) }
    var originalIsLength by rememberSaveable { mutableStateOf(true) }
    var confirmingRemove by rememberSaveable { mutableStateOf(false) }
    var askingCancel by rememberSaveable { mutableStateOf(false) }

    // The kind as it was when the sheet opened
    var openedRow by rememberSaveable { mutableStateOf<String?>(null) }

    // Whether the sheet edits follows editingId alone, so a kind removed elsewhere stays an edit
    val editing = editingId?.let { id -> measureKinds.find { it.id == id } }
    val gone = editingId != null && data != null && editing == null
    val changed = name != originalName || isLength != originalIsLength

    fun openNew() {
        editingId = null
        openedRow = null
        name = ""
        originalName = ""
        isLength = true
        originalIsLength = true
        confirmingRemove = false
        askingCancel = false
        model.clearResult()
        sheetOpen = true
    }

    fun openEdit(kind: OwnMeasureKindRow) {
        editingId = kind.id
        openedRow = kind.record?.json
        name = kind.name
        originalName = kind.name
        isLength = kind.isLength
        originalIsLength = kind.isLength
        confirmingRemove = false
        askingCancel = false
        model.clearResult()
        sheetOpen = true
    }

    fun closeSheet() {
        model.question.clear()
        sheetOpen = false
        confirmingRemove = false
        askingCancel = false
    }

    val result = model.result
    LaunchedEffect(result) {
        if (result is OwnKindsResult.Saved) closeSheet()
    }

    val list = rememberKeptListState(collection.space.id, ready = data != null && !model.failed)
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        LazyColumn(
            Modifier.widthIn(max = PageWidth).fillMaxWidth(),
            state = list,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp),
        ) {
            item(key = "back") {
                LinkButton(stringResource(R.string.back), onBack)
            }
            item(key = "heading") {
                Text(
                    stringResource(R.string.own_kinds_measure_title),
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineLarge,
                )
            }
            item(key = "hint") {
                Hint(stringResource(R.string.own_kinds_measure_hint))
            }
            when {
                model.failed -> item(key = "failed") {
                    Message(stringResource(R.string.plants_failed), error = true)
                    OutlineButton(stringResource(R.string.plants_retry), { model.load(collection, danish) })
                }
                data == null -> item(key = "loading") {
                    CircularProgressIndicator(
                        Modifier.padding(top = 16.dp).semantics {
                            contentDescription = resources.getString(R.string.own_kinds_loading)
                        },
                    )
                }
                measureKinds.isEmpty() -> item(key = "empty") {
                    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.own_kinds_measure_empty_title),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Hint(stringResource(R.string.own_kinds_measure_empty_text))
                        if (canEdit) {
                            MainButton(stringResource(R.string.own_kinds_measure_add), ::openNew)
                        }
                    }
                }
                else -> {
                    if (canEdit) {
                        item(key = "add") {
                            MainButton(
                                stringResource(R.string.own_kinds_measure_add),
                                ::openNew,
                                Modifier.padding(top = 8.dp, bottom = 12.dp),
                            )
                        }
                    }
                    item(key = "your-kinds") {
                        Text(
                            stringResource(R.string.own_kinds_measure_your_kinds),
                            Modifier.padding(top = 8.dp, bottom = 6.dp).semantics { heading() },
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                    for (kind in measureKinds) {
                        item(key = "kind:${kind.id}") {
                            MeasureKindRow(kind, onClick = if (canEdit) ({ openEdit(kind) }) else null)
                        }
                    }
                }
            }
        }
    }

    if (sheetOpen && canEdit) {
        val title = if (editingId == null) {
            stringResource(R.string.own_kinds_measure_sheet_add)
        } else {
            stringResource(R.string.own_kinds_measure_sheet_edit)
        }
        // The sheet asks about a tap beside it. This is for what comes from outside the app, like the widget.
        val saved = result is OwnKindsResult.Saved
        GuardForm("own-measure-kind", collection.space.id, makes = null, unsaved = !saved && (changed || model.busy), photos = false, leave = ::closeSheet, saving = model.busy)
        PlaceSheet(title, onDismiss = ::closeSheet, changed = changed, saving = model.busy) {
            if (confirmingRemove && editingId != null) {
                MeasureResultMessage(result)
                Text(
                    stringResource(R.string.own_kinds_measure_remove_confirm, originalName),
                    style = MaterialTheme.typography.bodyLarge,
                )
                FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MainButton(
                        stringResource(R.string.own_kinds_remove),
                        { editingId?.let { model.removeMeasure(collection, it, danish) } },
                        enabled = !model.busy,
                    )
                    LinkButton(stringResource(R.string.cancel), { confirmingRemove = false }, enabled = !model.busy)
                }
            } else {
                KindNameField(name, !model.busy) { name = it }

                if (gone && openedRow == null && result !is OwnKindsResult.Gone) {
                    Message(stringResource(R.string.own_kinds_measure_gone), error = true)
                }

                if (editingId == null) {
                    MeasuredAs(isLength, !model.busy) { isLength = it }
                } else {
                    val fixedWord = stringResource(
                        if (isLength) R.string.own_kinds_measure_fixed_length
                        else R.string.own_kinds_measure_fixed_count
                    )
                    Hint(stringResource(R.string.own_kinds_measure_fixed, fixedWord))
                }

                MeasureResultMessage(result)

                val save = {
                    val id = editingId
                    if (id == null) {
                        model.addMeasure(collection, name, isLength, danish)
                    } else {
                        model.renameMeasure(collection, id, name, originalName, danish, openedRow)
                    }
                }
                NewerVersion(model.question, remember(resources) { KindWords(resources) }, enabled = !model.busy,
                    onBringBack = save, onLeave = ::closeSheet, modifier = Modifier.padding(top = 12.dp))

                FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MainButton(
                        stringResource(
                            if (editingId == null) R.string.own_kinds_add else R.string.own_kinds_save
                        ), save,
                        enabled = !model.busy && name.isNotBlank(),
                    )
                    if (editingId != null) {
                        LinkButton(
                            stringResource(R.string.own_kinds_remove),
                            { confirmingRemove = true },
                            enabled = !model.busy,
                        )
                    }
                    LinkButton(
                        stringResource(R.string.cancel),
                        { if (changed) askingCancel = true else closeSheet() },
                        enabled = !model.busy,
                    )
                }
            }
        }
    }
    if (askingCancel) {
        LeaveDialog(stay = { askingCancel = false }) {
            askingCancel = false
            closeSheet()
        }
    }
}

@Composable
internal fun KindNameField(name: String, enabled: Boolean, change: (String) -> Unit) {
    OutlinedTextField(
        value = name,
        onValueChange = { change(withinLetters(name, it)) },
        Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.own_kinds_measure_name)) },
        placeholder = { Text(stringResource(R.string.own_kinds_measure_name_placeholder)) },
        singleLine = true,
        enabled = enabled,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MeasuredAs(isLength: Boolean, enabled: Boolean, pick: (Boolean) -> Unit) {
    Text(
        stringResource(R.string.own_kinds_measure_measured_as),
        Modifier.padding(top = 12.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleMedium,
    )
    val measuredAsGroup = stringResource(R.string.own_kinds_measure_measured_as)
    FlowRow(
        Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = measuredAsGroup },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        PickChip(stringResource(R.string.own_kinds_measure_length), isLength, { pick(true) }, enabled = enabled)
        PickChip(stringResource(R.string.own_kinds_measure_count), !isLength, { pick(false) }, enabled = enabled)
    }
}

/** What the last save or remove left, in the sheet that asked for it. */
@Composable
internal fun MeasureResultMessage(result: OwnKindsResult?) {
    when (result) {
        is OwnKindsResult.AlreadyExists ->
            Message(stringResource(R.string.own_kinds_measure_already_have, result.existingName), error = true)
        is OwnKindsResult.NameTaken ->
            Message(stringResource(R.string.own_kinds_measure_name_taken, result.existingName), error = true)
        is OwnKindsResult.BuiltInName ->
            Message(stringResource(R.string.own_kinds_measure_name_built_in, result.name), error = true)
        is OwnKindsResult.Gone ->
            Message(stringResource(R.string.own_kinds_measure_gone), error = true)
        is OwnKindsResult.Failed ->
            Message(stringResource(R.string.act_save_failed), error = true)
        else -> Unit
    }
}

/** A row in the list: the kind's name and a line about its type and how many measurements use it. */
@Composable
private fun MeasureKindRow(kind: OwnMeasureKindRow, onClick: (() -> Unit)?) {
    val typeText = stringResource(
        if (kind.isLength) R.string.own_kinds_measure_row_length else R.string.own_kinds_measure_row_count
    )
    val useLine = if (kind.useCount == 0) {
        stringResource(R.string.own_kinds_measure_row_unused, typeText)
    } else {
        pluralStringResource(R.plurals.own_kinds_measure_row_used, kind.useCount, typeText, kind.useCount)
    }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(kind.name, style = MaterialTheme.typography.titleMedium)
            Text(
                useLine,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
