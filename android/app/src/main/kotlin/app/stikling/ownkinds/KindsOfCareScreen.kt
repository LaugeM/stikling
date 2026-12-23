package app.stikling.ownkinds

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.CollectionView
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.CareKind
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.MainButton
import app.stikling.rooms.Message
import app.stikling.rooms.PickChip
import app.stikling.rooms.PlaceSheet

private val PageWidth = 600.dp
private const val MOST_LETTERS = 60

/** The person's own kinds of care, under More. Only for one who may edit the collection. */
@Composable
internal fun KindsOfCareScreen(collection: CollectionView, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val resources = LocalResources.current
    val language = stringResource(R.string.today_language)
    val danish = language == "da"
    val model: OwnKindsViewModel = viewModel(factory = OwnKindsViewModel.Factory)
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val active = sync.active?.takeIf { it.space == collection.space }
    LaunchedEffect(collection, active, danish) {
        model.load(collection, danish)
    }
    KindsOfCareScreen(model, collection, active?.canEdit == true, danish, onBack)
}

@Composable
internal fun KindsOfCareScreen(
    model: OwnKindsViewModel,
    collection: CollectionView,
    canEdit: Boolean,
    danish: Boolean,
    onBack: () -> Unit,
) {
    val resources = LocalResources.current
    val data = model.data(collection.space)
    val careKinds = data?.careKinds.orEmpty()

    // The sheet's state, kept through a turn of the phone
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var originalName by rememberSaveable { mutableStateOf("") }
    var countsAsCode by rememberSaveable { mutableStateOf<Int?>(null) }
    var originalCountsAsCode by rememberSaveable { mutableStateOf<Int?>(null) }
    var onHistory by rememberSaveable { mutableStateOf(false) }
    var originalOnHistory by rememberSaveable { mutableStateOf(false) }
    var alsoChange by rememberSaveable { mutableStateOf(false) }
    var confirmingRemove by rememberSaveable { mutableStateOf(false) }
    var entryCount by rememberSaveable { mutableStateOf(0) }

    val editing = editingId?.let { id -> careKinds.find { it.id == id } }
    val countsAsChanged = editing != null && countsAsCode != originalCountsAsCode
    val showAlsoChange = editing != null && countsAsChanged && entryCount > 0
    val changed = name != originalName || countsAsCode != originalCountsAsCode || onHistory != originalOnHistory

    fun openNew() {
        editingId = null
        name = ""
        originalName = ""
        countsAsCode = null
        originalCountsAsCode = null
        onHistory = false
        originalOnHistory = false
        alsoChange = false
        confirmingRemove = false
        entryCount = 0
        model.clearResult()
        sheetOpen = true
    }

    fun openEdit(kind: OwnCareKindRow) {
        editingId = kind.id
        name = kind.name
        originalName = kind.name
        countsAsCode = kind.countsAsCode
        originalCountsAsCode = kind.countsAsCode
        onHistory = kind.onHistory
        originalOnHistory = kind.onHistory
        alsoChange = false
        confirmingRemove = false
        entryCount = kind.entryCount
        model.clearResult()
        sheetOpen = true
    }

    fun closeSheet() {
        sheetOpen = false
        confirmingRemove = false
    }

    // What the last save or remove left, shown in the sheet or on the page
    val result = model.result
    LaunchedEffect(result) {
        if (result is OwnKindsResult.Saved || result is OwnKindsResult.CareSaved) {
            if (result is OwnKindsResult.CareSaved && result.changedEntries < result.entryCount && result.changedEntries > 0) {
                // The message about how many entries were changed stays on the page
            } else {
                closeSheet()
            }
        }
    }

    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        LazyColumn(
            Modifier.widthIn(max = PageWidth).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp),
        ) {
            item(key = "back") {
                LinkButton(stringResource(R.string.back), onBack)
            }
            item(key = "heading") {
                Text(
                    stringResource(R.string.own_kinds_care_title),
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineLarge,
                )
            }
            item(key = "hint") {
                Hint(stringResource(R.string.own_kinds_care_hint))
            }
            when {
                model.failed -> item(key = "failed") {
                    Message(stringResource(R.string.plants_failed), error = true)
                    OutlineButton(stringResource(R.string.plants_retry), { model.load(collection, danish) })
                }
                data == null -> item(key = "loading") {
                    CircularProgressIndicator(Modifier.padding(top = 16.dp))
                }
                careKinds.isEmpty() -> item(key = "empty") {
                    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.own_kinds_care_empty_title),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Hint(stringResource(R.string.own_kinds_care_empty_text))
                        if (canEdit) {
                            MainButton(stringResource(R.string.own_kinds_care_add), ::openNew)
                        }
                    }
                }
                else -> {
                    if (canEdit) {
                        item(key = "add") {
                            MainButton(
                                stringResource(R.string.own_kinds_care_add_plus),
                                ::openNew,
                                Modifier.padding(top = 8.dp, bottom = 12.dp),
                            )
                        }
                    }
                    item(key = "your-kinds") {
                        Text(
                            stringResource(R.string.own_kinds_care_your_kinds),
                            Modifier.padding(top = 8.dp, bottom = 6.dp).semantics { heading() },
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                    for (kind in careKinds) {
                        item(key = "kind:${kind.id}") {
                            KindRow(kind, danish, onClick = { if (canEdit) openEdit(kind) })
                        }
                    }
                    // The message about changed entries stays after the sheet closes
                    if (result is OwnKindsResult.CareSaved && result.changedEntries < result.entryCount) {
                        item(key = "changed-message") {
                            Message(
                                pluralStringResource(
                                    R.plurals.own_kinds_care_changed,
                                    result.entryCount,
                                    result.changedEntries,
                                    result.entryCount,
                                ),
                                error = false,
                            )
                        }
                    }
                }
            }
        }
    }

    if (sheetOpen && canEdit) {
        val title = if (editing == null) {
            stringResource(R.string.own_kinds_care_sheet_add)
        } else {
            stringResource(R.string.own_kinds_care_sheet_edit)
        }
        PlaceSheet(title, onDismiss = ::closeSheet, changed = changed, saving = model.busy) {
            if (confirmingRemove && editing != null) {
                Text(
                    stringResource(R.string.own_kinds_care_remove_confirm, editing.name),
                    style = MaterialTheme.typography.bodyLarge,
                )
                FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MainButton(
                        stringResource(R.string.own_kinds_remove),
                        { model.removeCare(collection, editing.id, danish) },
                        enabled = !model.busy,
                    )
                    LinkButton(stringResource(R.string.cancel), { confirmingRemove = false }, enabled = !model.busy)
                }
            } else {
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= MOST_LETTERS) name = it },
                    Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.own_kinds_care_name)) },
                    placeholder = { Text(stringResource(R.string.own_kinds_care_name_placeholder)) },
                    singleLine = true,
                    enabled = !model.busy,
                )

                Text(
                    stringResource(R.string.own_kinds_care_counts_as),
                    Modifier.padding(top = 12.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    PickChip(
                        stringResource(R.string.own_kinds_care_neither),
                        countsAsCode == null,
                        { countsAsCode = null },
                        enabled = !model.busy,
                    )
                    PickChip(
                        stringResource(R.string.own_kinds_care_watering),
                        countsAsCode == CareKind.Watered.ordinal,
                        { countsAsCode = CareKind.Watered.ordinal },
                        enabled = !model.busy,
                    )
                    PickChip(
                        stringResource(R.string.own_kinds_care_feed),
                        countsAsCode == CareKind.Fertilised.ordinal,
                        { countsAsCode = CareKind.Fertilised.ordinal },
                        enabled = !model.busy,
                    )
                }
                Hint(stringResource(R.string.own_kinds_care_counts_as_hint))

                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = onHistory,
                            enabled = !model.busy,
                            role = Role.Switch,
                            onValueChange = { onHistory = it },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        stringResource(R.string.own_kinds_care_on_history),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Switch(checked = onHistory, onCheckedChange = null, enabled = !model.busy)
                }

                if (showAlsoChange) {
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = alsoChange,
                                enabled = !model.busy,
                                role = Role.Checkbox,
                                onValueChange = { alsoChange = it },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Checkbox(checked = alsoChange, onCheckedChange = null, enabled = !model.busy)
                        Text(
                            pluralStringResource(R.plurals.own_kinds_care_also_change, entryCount, entryCount),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }

                when (val r = model.result) {
                    is OwnKindsResult.AlreadyExists ->
                        Message(stringResource(R.string.own_kinds_care_already_have, r.existingName), error = true)
                    is OwnKindsResult.Gone ->
                        Message(stringResource(R.string.own_kinds_care_gone), error = true)
                    is OwnKindsResult.Failed ->
                        Message(stringResource(R.string.act_save_failed), error = true)
                    else -> Unit
                }

                FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MainButton(
                        stringResource(
                            if (editing == null) R.string.own_kinds_add else R.string.own_kinds_save
                        ),
                        {
                            if (editing == null) {
                                val countsAs = when (countsAsCode) {
                                    CareKind.Watered.ordinal -> CareKind.Watered
                                    CareKind.Fertilised.ordinal -> CareKind.Fertilised
                                    else -> null
                                }
                                model.addCare(collection, name, countsAs, onHistory, danish)
                            } else {
                                model.saveCare(
                                    collection, editing.id, name, originalName,
                                    countsAsCode, originalCountsAsCode,
                                    onHistory, originalOnHistory,
                                    alsoChange, danish,
                                )
                            }
                        },
                        enabled = !model.busy && name.isNotBlank(),
                    )
                    if (editing != null) {
                        LinkButton(
                            stringResource(R.string.own_kinds_remove),
                            { confirmingRemove = true },
                            enabled = !model.busy,
                        )
                    }
                    LinkButton(stringResource(R.string.cancel), ::closeSheet, enabled = !model.busy)
                }
            }
        }
    }
}

/** A row in the list: the kind's name and a line about what it counts as and how many use it. */
@Composable
private fun KindRow(kind: OwnCareKindRow, danish: Boolean, onClick: () -> Unit) {
    val countsText = when (kind.countsAs) {
        CareKind.Watered -> stringResource(R.string.own_kinds_care_use_watered)
        CareKind.Fertilised -> stringResource(R.string.own_kinds_care_use_feed)
        else -> stringResource(R.string.own_kinds_care_use_neither)
    }
    val useLine = if (kind.onHistory) {
        stringResource(R.string.own_kinds_care_use_on_history, countsText)
    } else {
        countsText
    }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = true, role = Role.Button, onValueChange = { onClick() })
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
