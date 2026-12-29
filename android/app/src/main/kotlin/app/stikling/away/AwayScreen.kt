package app.stikling.away

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.LeaveDialog
import app.stikling.Loading
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.AwayKind
import app.stikling.core.care.AwayStretch
import app.stikling.edits.NewerVersion
import app.stikling.plantform.ChipLabel
import app.stikling.plantform.FormPlace
import app.stikling.plantform.GuardForm
import app.stikling.plantform.GuardFormPlace
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plants.DayField
import app.stikling.plants.Meta
import app.stikling.plants.Retry
import app.stikling.plants.iconSize
import app.stikling.problems.BackButton
import app.stikling.rememberKeptListState
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.Message
import app.stikling.rooms.PickChip
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toJavaLocalDate

/** The away and quiet time page, under More. */
@Composable
internal fun AwayScreen(
    collection: CollectionView,
    onBack: () -> Unit,
    openEditId: String? = null,
    openedFromToday: Boolean = false,
    navId: Int = 0,
    onSitter: (() -> Unit)? = null,
    returnToSheet: Boolean = false,
) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val model: AwayViewModel = viewModel(key = "away-${collection.space.id}", factory = AwayViewModel.Factory)
    val sync by app.sync.state.collectAsStateWithLifecycle()
    // For a moment after a change of collection the two can differ, so the list is read when they agree
    val active = sync.active?.takeIf { it.space == collection.space }
    AwayScreen(app, model, collection, active, onBack, openEditId, openedFromToday, navId, onSitter, returnToSheet)
}

@Composable
internal fun AwayScreen(
    app: StiklingApplication,
    model: AwayViewModel,
    collection: CollectionView,
    active: ActiveRecords?,
    onBack: () -> Unit,
    openEditId: String? = null,
    openedFromToday: Boolean = false,
    navId: Int = 0,
    onSitter: (() -> Unit)? = null,
    returnToSheet: Boolean = false,
) {
    val mayEdit = active?.canEdit == true
    val data = model.data(collection.space)
    val draft = model.draft
    LaunchedEffect(model, collection, active, navId) { model.load(collection) }
    // The reads begun before this opening. Its form waits for a later one.
    val readsBefore = remember(model, navId) { model.reads }
    val fresh = model.data(collection.space, after = readsBefore)
    val guard = LocalUnsavedForms.current
    val formId = "away|${collection.space.id}"
    // The model outlives the page, so it still has a form that was left while the page wasn't drawn
    val keeps = remember(model, navId) { guard?.knows(formId) != false }
    LaunchedEffect(model, navId, openEditId, fresh, mayEdit) {
        model.arrive(navId, openEditId, openedFromToday, fresh.takeIf { mayEdit }, keeps)
    }
    // A save closes the form asynchronously. Return to the sheet once that happens.
    var sawForm by rememberSaveable(navId) { mutableStateOf(false) }
    LaunchedEffect(returnToSheet, draft != null) {
        if (returnToSheet) {
            if (draft != null) sawForm = true else if (sawForm) onBack()
        }
    }
    val today = model.today()
    val resources = LocalResources.current
    val locale = resources.configuration.locales[0]
    val dateFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val longDayPattern = stringResource(R.string.today_format_long_day)
    val longDay = remember(locale, longDayPattern) { DateTimeFormatter.ofPattern(longDayPattern, locale) }
    var asking by rememberSaveable { mutableStateOf(false) }
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }

    // The web's page needs the right to edit, so an open form closes when the role loses it
    val lostEdit = active?.canEdit == false
    LaunchedEffect(lostEdit) {
        if (lostEdit) {
            asking = false
            confirmingDelete = false
            model.closeForm()
        }
    }

    // Back from the form asks before what was changed is dropped. Only the form that
    // Today's Change opened goes back to Today; one opened from the list goes back to the list.
    val leaveForm = {
        guard?.forget(formId)
        model.closeForm()
        if (model.formFromToday) onBack()
    }
    val closeForm = { if (model.busy) Unit else if (draft?.changed == true) asking = true else leaveForm() }
    GuardFormPlace(FormPlace.More)
    if (draft != null) GuardForm(formId, collection.space.id, makes = null, unsaved = draft.changed || model.busy, photos = false, leave = leaveForm,
        saving = model.busy)
    BackHandler(enabled = draft != null) { closeForm() }

    // Out here, so the list is also where it was after a form
    val list = rememberKeptListState(collection.space.id, ready = data != null && !model.failed)
    if (draft == null) {
        AwayList(list, model, collection, data, mayEdit, today, dateFormat, onBack,
            onSitter = onSitter.takeUnless { returnToSheet },
            onAdd = {
                model.handled(navId)
                model.openNew()
            },
            onOpen = {
                model.handled(navId)
                model.openEdit(it)
            },
        )
    } else {
        AwayForm(model, collection, draft, today, dateFormat, longDay, closeForm, leaveForm,
            onDelete = { confirmingDelete = true },
        )
    }

    if (asking) LeaveDialog(stay = { asking = false }) {
        asking = false
        leaveForm()
    }
    if (confirmingDelete && draft != null) AlertDialog(
        onDismissRequest = { confirmingDelete = false },
        containerColor = MaterialTheme.colorScheme.surface,
        text = { Text(stringResource(R.string.away_edit_delete_confirm)) },
        confirmButton = {
            TextButton({ confirmingDelete = false; model.remove(collection) }, enabled = !model.busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text(stringResource(R.string.away_delete))
            }
        },
        dismissButton = {
            TextButton({ confirmingDelete = false }, enabled = !model.busy) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun AwayList(
    list: LazyListState,
    model: AwayViewModel,
    collection: CollectionView,
    data: AwayData?,
    mayEdit: Boolean,
    today: LocalDate,
    dateFormat: DateTimeFormatter,
    onBack: () -> Unit,
    onSitter: (() -> Unit)?,
    onAdd: () -> Unit,
    onOpen: (AwayStretch) -> Unit,
) {
    LazyColumn(
        Modifier.widthIn(max = 600.dp).fillMaxSize(),
        state = list,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item { BackButton(stringResource(R.string.back), onBack) }
        item {
            Text(stringResource(R.string.away_title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineLarge)
        }
        if (mayEdit) item {
            val addLabel = stringResource(R.string.away_add_label)
            Button(onClick = onAdd, modifier = Modifier.heightIn(min = 48.dp).semantics {
                contentDescription = addLabel
            }) { Text(stringResource(R.string.away_add)) }
        }
        if (mayEdit && onSitter != null) item {
            TextButton(onClick = onSitter) { Text(stringResource(R.string.sitter_sheet_away_sitter_sheet)) }
        }
        item { Hint(stringResource(R.string.away_hint)) }
        when {
            model.failed -> item { Retry(R.string.away_failed) { model.load(collection) } }
            data == null -> item { Loading(Modifier.padding(32.dp)) }
            else -> {
                if (data.stretches.isEmpty()) item { Text(stringResource(R.string.away_empty)) }
                items(data.stretches, key = { it.id }) { stretch ->
                    StretchCard(stretch, mayEdit, today, dateFormat, onOpen)
                }
                item {
                    BackLengthSection(model, collection, data.backLength, model.lengthProblem)
                }
            }
        }
    }
}

/** A card for one stretch: an icon for the kind, its name, the days, and whether it is on now. */
@Composable
private fun StretchCard(
    stretch: AwayStretch,
    mayEdit: Boolean,
    today: LocalDate,
    dateFormat: DateTimeFormatter,
    onOpen: (AwayStretch) -> Unit,
) {
    val range = stringResource(R.string.away_range,
        stretch.from.toJavaLocalDate().format(dateFormat),
        stretch.until.toJavaLocalDate().format(dateFormat))
    val status = when {
        stretch.isOn(today) -> stringResource(R.string.away_on_now)
        stretch.from > today -> stringResource(R.string.away_coming_up)
        else -> null
    }
    val shape = MaterialTheme.shapes.medium
    val border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    val modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    if (mayEdit) {
        Surface(onClick = { onOpen(stretch) }, modifier = modifier, shape = shape, border = border) {
            StretchCardContent(stretch, range, status)
        }
    } else {
        Surface(modifier = modifier, shape = shape, border = border) {
            StretchCardContent(stretch, range, status)
        }
    }
}

@Composable
private fun StretchCardContent(stretch: AwayStretch, range: String, status: String?) {
    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(if (stretch.kind == AwayKind.Away) R.drawable.ic_parcel else R.drawable.ic_moon),
            contentDescription = null, modifier = Modifier.size(iconSize(24)),
            tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(if (stretch.kind == AwayKind.Away) R.string.away_kind_away else R.string.away_kind_quiet),
                style = MaterialTheme.typography.titleMedium)
            Meta(listOfNotNull(range, status).joinToString(" "))
        }
    }
}

/** How many plants and cuttings Today lists first on the day back. A personal setting, so everyone may change it. */
@Composable
private fun BackLengthSection(model: AwayViewModel, collection: CollectionView, backLength: Int, problem: AwayProblem?) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.away_after_break), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge)
        ChipLabel(stringResource(R.string.away_look_first))
        val group = stringResource(R.string.away_look_first)
        FlowRow(Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = group },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val all = stringResource(R.string.away_all)
            for ((value, label) in listOf(3 to "3", 5 to "5", 10 to "10", 0 to all)) {
                PickChip(label, backLength == value, {
                    if (value != backLength) model.setBackLength(collection, value)
                }, enabled = !model.savingLength)
            }
        }
        Hint(stringResource(R.string.away_after_break_hint))
        if (problem != null) Message(problemText(problem), error = true)
    }
}

@Composable
private fun AwayForm(
    model: AwayViewModel,
    collection: CollectionView,
    draft: AwayDraft,
    today: LocalDate,
    dateFormat: DateTimeFormatter,
    longDay: DateTimeFormatter,
    onBack: () -> Unit,
    onLeave: () -> Unit,
    onDelete: () -> Unit,
) {
    // The error is at the top while Save is at the bottom, so it is brought into view when it comes
    val errorRequester = remember { BringIntoViewRequester() }
    val problem = model.problem
    LaunchedEffect(problem, model.tries) {
        if (problem != null) errorRequester.bringIntoView()
    }
    Column(
        Modifier.widthIn(max = 600.dp).fillMaxSize()
            .verticalScroll(rememberScrollState()).imePadding()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BackButton(stringResource(R.string.back), onBack)
        Text(stringResource(if (draft.id == null) R.string.away_edit_title_new else R.string.away_edit_title),
            Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
        if (problem != null) {
            Message(problemText(problem), error = true,
                modifier = Modifier.bringIntoViewRequester(errorRequester))
        }

        ChipLabel(stringResource(R.string.away_edit_what_it_is))
        val kindGroup = stringResource(R.string.away_edit_kind)
        FlowRow(Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = kindGroup },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PickChip(stringResource(R.string.away_kind_away), draft.kind == AwayKind.Away,
                { model.update { it.copy(kind = AwayKind.Away) } }, enabled = !model.busy)
            PickChip(stringResource(R.string.away_kind_quiet), draft.kind == AwayKind.Quiet,
                { model.update { it.copy(kind = AwayKind.Quiet) } }, enabled = !model.busy)
        }

        if (draft.kind == AwayKind.Away) {
            DayField(stringResource(R.string.away_edit_leaving),
                draft.from.toJavaLocalDate().format(dateFormat), draft.from, today, null,
            ) { day -> model.update { it.withFrom(day) } }
            DayField(stringResource(R.string.away_edit_back_on),
                draft.until.toJavaLocalDate().format(dateFormat), draft.until, today, null,
            ) { day -> model.update { it.copy(until = day, untilTouched = true) } }
            Hint(stringResource(R.string.away_edit_asks_again_from))
        } else {
            DayField(stringResource(R.string.away_edit_from),
                draft.from.toJavaLocalDate().format(dateFormat), draft.from, today, null,
            ) { day -> model.update { it.copy(from = day) } }
            ChipLabel(stringResource(R.string.away_edit_for))
            val forGroup = stringResource(R.string.away_edit_for)
            FlowRow(Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = forGroup },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((length, label) in listOf(
                    QuietLength.Week to R.string.away_edit_week,
                    QuietLength.TwoWeeks to R.string.away_edit_two_weeks,
                    QuietLength.Month to R.string.away_edit_month,
                    QuietLength.Date to R.string.away_edit_pick_date,
                )) {
                    PickChip(stringResource(label), draft.length == length,
                        { model.update { it.copy(length = length) } }, enabled = !model.busy)
                }
            }
            if (draft.length == QuietLength.Date) {
                DayField(stringResource(R.string.away_edit_until),
                    draft.until.toJavaLocalDate().format(dateFormat), draft.until, today, null,
                ) { day -> model.update { it.copy(until = day) } }
            }
            Hint(stringResource(R.string.away_edit_asks_again_on, draft.end.toJavaLocalDate().format(longDay)))
        }

        val resources = LocalResources.current
        NewerVersion(model.question, remember(resources, dateFormat) { AwayWords(resources, dateFormat) }, enabled = !model.busy,
            onBringBack = { model.save(collection) }, onLeave = onLeave)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ model.save(collection) }, Modifier.heightIn(min = 48.dp), enabled = !model.busy) {
                Text(stringResource(R.string.away_save))
            }
            LinkButton(stringResource(R.string.cancel), onBack, enabled = !model.busy)
        }
        if (draft.id != null) {
            TextButton(onClick = onDelete, enabled = !model.busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.away_delete))
            }
        }
    }
}

@Composable
private fun problemText(problem: AwayProblem): String = when (problem.kind) {
    AwayProblemKind.Gone -> stringResource(R.string.away_edit_not_found)
    AwayProblemKind.Unreadable -> stringResource(R.string.away_edit_unreadable)
    AwayProblemKind.BackAfterLeave -> stringResource(R.string.away_edit_back_after_leave)
    AwayProblemKind.EndAfterStart -> stringResource(R.string.away_edit_end_after_start)
    AwayProblemKind.SaveFailed -> stringResource(R.string.away_edit_save_failed)
    AwayProblemKind.DeleteFailed -> stringResource(R.string.away_edit_delete_failed)
    AwayProblemKind.SettingsNotReady -> stringResource(R.string.away_settings_not_ready)
}
