package app.stikling.ownkinds

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import app.stikling.core.care.CareKind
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
private const val MOST_LETTERS = 60

/**
 * What the name field holds after an edit from [old] to [new], as a browser's maxlength of [most]
 * does it: an edit that shortens is always let in, and a paste is cut to what there is room for.
 * A letter made of two characters is never cut through.
 */
internal fun withinLetters(old: String, new: String, most: Int = MOST_LETTERS): String {
    if (new.length <= most || new.length < old.length) return new
    var start = old.commonPrefixWith(new).length
    var end = old.substring(start).commonSuffixWith(new.substring(start)).length
    if (start > 0 && new[start - 1].isHighSurrogate()) start--
    if (end > 0 && new[new.length - end].isLowSurrogate()) end--
    var room = (most - start - end).coerceAtLeast(0)
    val added = new.substring(start, new.length - end)
    if (room in 1..<added.length && added[room - 1].isHighSurrogate()) room--
    return new.substring(0, start) + added.take(room) + new.substring(new.length - end)
}

internal fun kindsOfCareViewModelKey(space: RecordSpace) = "own-care-kinds|${space.owner.name}|${space.id}"

/** The person's own kinds of care, under More. Only for one who may edit the collection. */
@Composable
internal fun KindsOfCareScreen(collection: CollectionView, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val resources = LocalResources.current
    val language = stringResource(R.string.today_language)
    val danish = language == "da"
    val model: OwnKindsViewModel = viewModel(
        key = kindsOfCareViewModelKey(collection.space),
        factory = OwnKindsViewModel.Factory,
    )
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
    var askingCancel by rememberSaveable { mutableStateOf(false) }
    var entryCount by rememberSaveable { mutableStateOf(0) }

    // The kind as it was when the sheet opened
    var openedRow by rememberSaveable { mutableStateOf<String?>(null) }

    // Whether the sheet edits follows editingId alone, so a kind removed elsewhere stays an edit
    val editing = editingId?.let { id -> careKinds.find { it.id == id } }
    val gone = editingId != null && data != null && editing == null
    val storedCountsAsCode = editing?.countsAsCode ?: originalCountsAsCode
    val newerVersion = editingId != null && storedCountsAsCode != null &&
        storedCountsAsCode != CareKind.Watered.ordinal && storedCountsAsCode != CareKind.Fertilised.ordinal
    val countsAsChanged = editingId != null && countsAsCode != originalCountsAsCode
    val showAlsoChange = editingId != null && countsAsChanged && entryCount > 0 && !newerVersion
    val changed = name != originalName || countsAsCode != originalCountsAsCode || onHistory != originalOnHistory

    fun openNew() {
        editingId = null
        openedRow = null
        name = ""
        originalName = ""
        countsAsCode = null
        originalCountsAsCode = null
        onHistory = false
        originalOnHistory = false
        alsoChange = false
        confirmingRemove = false
        askingCancel = false
        entryCount = 0
        model.clearResult()
        sheetOpen = true
    }

    fun openEdit(kind: OwnCareKindRow) {
        editingId = kind.id
        openedRow = kind.record?.json
        name = kind.name
        originalName = kind.name
        countsAsCode = kind.countsAsCode
        originalCountsAsCode = kind.countsAsCode
        onHistory = kind.onHistory
        originalOnHistory = kind.onHistory
        alsoChange = false
        confirmingRemove = false
        askingCancel = false
        entryCount = kind.entryCount
        model.clearResult()
        sheetOpen = true
    }

    fun closeSheet() {
        model.question.clear()
        sheetOpen = false
        confirmingRemove = false
        askingCancel = false
    }

    // What the last save or remove left, shown in the sheet or on the page
    val result = model.result
    LaunchedEffect(result) {
        if (result is OwnKindsResult.Saved || result is OwnKindsResult.CareSaved) closeSheet()
    }
    // The saved line belongs to this visit to the page only, which a turn of the phone doesn't end
    val activity = LocalActivity.current
    DisposableEffect(model) { onDispose { if (activity?.isChangingConfigurations != true) model.clearResult() } }

    val listState = rememberKeptListState(collection.space.id, ready = data != null && !model.failed)
    val changedLine = result is OwnKindsResult.CareSaved && result.countsAsChanged && result.alsoChange &&
        result.changedEntries < result.entryCount
    LaunchedEffect(changedLine) {
        if (changedLine) {
            // The line is the last item, under the list: back, heading, hint, then add, the rows' heading and the rows
            listState.animateScrollToItem(3 + (if (canEdit) 1 else 0) + 1 + careKinds.size)
        }
    }

    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        LazyColumn(
            state = listState,
            modifier = Modifier.widthIn(max = PageWidth).fillMaxWidth(),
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
                    CircularProgressIndicator(
                        Modifier.padding(top = 16.dp).semantics {
                            contentDescription = resources.getString(R.string.own_kinds_loading)
                        },
                    )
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
                            KindRow(kind, danish, onClick = if (canEdit) ({ openEdit(kind) }) else null)
                        }
                    }
                    // The message about changed entries stays after the sheet closes
                    if (changedLine && result is OwnKindsResult.CareSaved) {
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
        val title = if (editingId == null) {
            stringResource(R.string.own_kinds_care_sheet_add)
        } else {
            stringResource(R.string.own_kinds_care_sheet_edit)
        }
        // The sheet asks about a tap beside it. This is for what comes from outside the app, like the widget.
        val saved = result is OwnKindsResult.Saved || result is OwnKindsResult.CareSaved
        GuardForm("own-care-kind", collection.space.id, makes = null, unsaved = !saved && (changed || model.busy), photos = false, leave = ::closeSheet, saving = model.busy)
        PlaceSheet(title, onDismiss = ::closeSheet, changed = changed, saving = model.busy) {
            if (confirmingRemove && editingId != null) {
                CareResultMessage(result)
                Text(
                    stringResource(R.string.own_kinds_care_remove_confirm, originalName),
                    style = MaterialTheme.typography.bodyLarge,
                )
                FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MainButton(
                        stringResource(R.string.own_kinds_remove),
                        { editingId?.let { model.removeCare(collection, it, danish) } },
                        enabled = !model.busy,
                    )
                    LinkButton(stringResource(R.string.cancel), { confirmingRemove = false }, enabled = !model.busy)
                }
            } else {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = withinLetters(name, it) },
                    Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.own_kinds_care_name)) },
                    placeholder = { Text(stringResource(R.string.own_kinds_care_name_placeholder)) },
                    singleLine = true,
                    enabled = !model.busy,
                )

                if (gone && openedRow == null && result !is OwnKindsResult.Gone) {
                    Message(stringResource(R.string.own_kinds_care_gone), error = true)
                }
                if (newerVersion && result !is OwnKindsResult.NewerVersion) {
                    Message(stringResource(R.string.own_kinds_care_newer_version), error = true)
                }

                Text(
                    stringResource(R.string.own_kinds_care_counts_as),
                    Modifier.padding(top = 12.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
                val countsAsGroup = stringResource(R.string.own_kinds_care_counts_as)
                FlowRow(
                    Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = countsAsGroup },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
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

                CareResultMessage(result)

                val save = {
                    val id = editingId
                    if (id == null) {
                        val countsAs = when (countsAsCode) {
                            CareKind.Watered.ordinal -> CareKind.Watered
                            CareKind.Fertilised.ordinal -> CareKind.Fertilised
                            else -> null
                        }
                        model.addCare(collection, name, countsAs, onHistory, danish)
                    } else {
                        model.saveCare(
                            collection, id, name, originalName,
                            countsAsCode, originalCountsAsCode,
                            onHistory, originalOnHistory,
                            alsoChange, danish, openedRow,
                        )
                    }
                }
                NewerVersion(model.question, remember(resources) { KindWords(resources) }, enabled = !model.busy,
                    onBringBack = save, onLeave = ::closeSheet, modifier = Modifier.padding(top = 12.dp))

                FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!newerVersion) {
                        MainButton(
                            stringResource(
                                if (editingId == null) R.string.own_kinds_add else R.string.own_kinds_save
                            ), save,
                            enabled = !model.busy && name.isNotBlank(),
                        )
                    }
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

/** What the last save or remove left, in the sheet that asked for it. */
@Composable
private fun CareResultMessage(result: OwnKindsResult?) {
    when (result) {
        is OwnKindsResult.AlreadyExists ->
            Message(stringResource(R.string.own_kinds_care_already_have, result.existingName), error = true)
        is OwnKindsResult.NameTaken ->
            Message(stringResource(R.string.own_kinds_care_name_taken, result.existingName), error = true)
        is OwnKindsResult.NewerVersion ->
            Message(stringResource(R.string.own_kinds_care_newer_version), error = true)
        is OwnKindsResult.Gone ->
            Message(stringResource(R.string.own_kinds_care_gone), error = true)
        is OwnKindsResult.Failed ->
            Message(stringResource(R.string.act_save_failed), error = true)
        else -> Unit
    }
}

/** A row in the list: the kind's name and a line about what it counts as and how many use it. */
@Composable
private fun KindRow(kind: OwnCareKindRow, danish: Boolean, onClick: (() -> Unit)?) {
    val newer = kind.countsAsCode != null &&
        kind.countsAsCode != CareKind.Watered.ordinal && kind.countsAsCode != CareKind.Fertilised.ordinal
    val useLine = if (newer) {
        stringResource(R.string.own_kinds_care_newer_version)
    } else {
        val countsText = when (kind.countsAs) {
            CareKind.Watered -> stringResource(R.string.own_kinds_care_use_watered)
            CareKind.Fertilised -> stringResource(R.string.own_kinds_care_use_feed)
            else -> stringResource(R.string.own_kinds_care_use_neither)
        }
        if (kind.onHistory) {
            stringResource(R.string.own_kinds_care_use_on_history, countsText)
        } else {
            countsText
        }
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
