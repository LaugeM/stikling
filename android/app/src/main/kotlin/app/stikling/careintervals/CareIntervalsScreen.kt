package app.stikling.careintervals

import android.util.Log
import kotlinx.serialization.json.Json
import app.stikling.edits.submissionKey
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.LeaveDialog
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.CareIntervalData
import app.stikling.core.care.CareIntervalProblem
import app.stikling.core.care.CareIntervalWrites
import app.stikling.core.model.CareInterval
import app.stikling.core.model.CareScope
import app.stikling.core.model.IntervalUnit
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.CareIntervals
import app.stikling.edits.NewerVersion
import app.stikling.plantform.FormPlace
import app.stikling.plantform.GuardForm
import app.stikling.plantform.GuardFormPlace
import app.stikling.rememberKeptListState
import app.stikling.today.SubjectNames
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.uuid.Uuid

private val PageWidth = 600.dp
private val ControlShape = RoundedCornerShape(10.dp)
private val CardShape = RoundedCornerShape(12.dp)
private const val NEW_INTERVAL = "__new__"
private const val TAG = "CareIntervalsScreen"

private sealed interface LoadState {
    data object Loading : LoadState
    data object Failed : LoadState
    data class Ready(val data: CareIntervalData) : LoadState
}

/** Care intervals list and form under More. */
@Composable
internal fun CareIntervalsScreen(
    collection: CollectionView,
    active: ActiveRecords,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    CareIntervalsScreen(
        collection = collection,
        active = active,
        openStore = { app.records.open() },
        language = stringResource(R.string.today_language),
        isCurrent = { app.sync.state.value.active == active },
        saved = { app.sync.localWrite(active) },
        onBack = onBack,
        modifier = modifier,
    )
}

@Composable
internal fun CareIntervalsScreen(
    collection: CollectionView,
    active: ActiveRecords,
    openStore: suspend () -> RecordStore,
    language: String,
    isCurrent: () -> Boolean,
    saved: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    clock: Clock = Clock.System,
    zone: TimeZone = TimeZone.currentSystemDefault(),
) {
    val controller = remember(active, openStore, clock, zone) {
        CareIntervalController(
            openStore = openStore,
            active = active,
            clock = clock,
            zone = zone,
            isCurrent = isCurrent,
            saved = saved,
            failed = { e -> Log.e(TAG, "Care interval write failed: ${e.javaClass.name}") },
        )
    }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by rememberSaveable(editing, stateSaver = CareIntervalDraft.Saver) { mutableStateOf(null) }
    // The form as it opened, to know whether anything was changed in it
    var opened by rememberSaveable(editing, stateSaver = CareIntervalDraft.Saver) { mutableStateOf(null) }
    // The interval as it was then, to know what was changed somewhere else since
    var openedJson by rememberSaveable(editing) { mutableStateOf<String?>(null) }
    val openedOn = remember(openedJson, opened) {
        val json = openedJson
        val form = opened
        if (json == null || form == null) null
        else OpenedInterval(RawRecord.read(active.space, RecordKinds.careIntervals.name, json), form)
    }
    var asking by rememberSaveable(editing) { mutableStateOf(false) }
    val writer = viewModel<CareIntervalWriter>(key = "care-intervals:${active.space.owner}:${active.space.id}")
    var retry by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf<LoadState>(LoadState.Loading) }

    LaunchedEffect(collection, retry, language) {
        // What is on screen stays while it is read again, so a sync doesn't take the form away mid typing
        if (state == LoadState.Failed) state = LoadState.Loading
        state = try {
            LoadState.Ready(controller.load(language))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Care intervals load failed: ${e.javaClass.name}")
            LoadState.Failed
        }
    }

    // Seed the form draft once when entering add or edit, without overwriting typed text after rotation.
    LaunchedEffect(editing, state) {
        val currentEditing = editing ?: return@LaunchedEffect
        val ready = state as? LoadState.Ready ?: return@LaunchedEffect
        if (draft == null) {
            draft = if (currentEditing == NEW_INTERVAL) {
                CareIntervalDraft()
            } else {
                openedJson = ready.data.rawIntervals[currentEditing]?.json
                ready.data.intervals.firstOrNull { it.id == currentEditing }
                    ?.let { CareIntervalDraft.from(it, ready.data.places) }
            }
            opened = draft
        }
    }

    val openEdit = editing
    val form = draft
    val changed = form != null && opened?.let(form::differsFrom) == true
    val leaveForm = {
        editing = null
        draft = null
        writer.question.clear()
    }
    // While it saves, the answer decides whether the form closes
    val closeForm = { if (writer.busy) Unit else if (changed) asking = true else leaveForm() }
    GuardFormPlace(FormPlace.More)
    if (openEdit != null) GuardForm("care-interval|${active.space.id}", active.space.id, makes = null,
        unsaved = if (form == null) null else changed || writer.busy, photos = false, leave = leaveForm, saving = writer.busy)
    BackHandler { if (openEdit != null) closeForm() else onBack() }

    // Out here, so the list is also where it was after a form
    val list = rememberKeptListState(collection.space.id, ready = state is LoadState.Ready)
    // The form also stays when the access to edit ends while it is open, so what was typed can still be read
    if (openEdit != null) {
        CareIntervalEditScreen(
            canEdit = active.canEdit,
            isNew = openEdit == NEW_INTERVAL,
            editingId = openEdit.takeUnless { it == NEW_INTERVAL },
            openedOn = openedOn,
            state = state,
            draft = draft,
            onDraftChange = { draft = it },
            controller = controller,
            writer = writer,
            language = language,
            clock = clock,
            zone = zone,
            onRetry = { retry++ },
            onDone = {
                leaveForm()
                retry++
            },
            onCancel = closeForm,
            onLeave = leaveForm,
            modifier = modifier,
        )
        if (asking) LeaveDialog(stay = { asking = false }, leave = leaveForm)
    } else {
        CareIntervalListScreen(
            list = list,
            state = state,
            canEdit = active.canEdit,
            language = language,
            onBack = onBack,
            onRetry = { retry++ },
            onAdd = {
                writer.question.clear()
                editing = NEW_INTERVAL
            },
            onOpen = { id ->
                writer.question.clear()
                editing = id
            },
            modifier = modifier,
        )
    }
}

@Composable
private fun CareIntervalListScreen(
    list: LazyListState,
    state: LoadState,
    canEdit: Boolean,
    language: String,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onAdd: () -> Unit,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val resources = LocalResources.current
    val colors = MaterialTheme.colorScheme
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = PageWidth).fillMaxWidth(),
            state = list,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        ) {
            item(key = "back") {
                BackButton(stringResource(R.string.back), onBack)
            }
            item(key = "head") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.ci_title),
                        Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineLarge,
                        color = colors.onBackground,
                    )
                    Text(
                        stringResource(R.string.ci_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(16.dp))
            }
            when (state) {
                LoadState.Loading -> item(key = "loading") {
                    CircularProgressIndicator(Modifier.padding(top = 8.dp))
                }
                LoadState.Failed -> item(key = "failed") {
                    ErrorRetry(stringResource(R.string.ci_load_failed), onRetry)
                }
                is LoadState.Ready -> {
                    val data = state.data
                    if (data.intervals.isEmpty()) {
                        item(key = "empty") {
                            EmptyIntervalsCard(canEdit = canEdit, onAdd = onAdd)
                        }
                    } else {
                        val ownById = data.ownKinds.associateBy { it.id }
                        val feedById = data.feeds.associateBy { it.id }
                        item(key = "list") {
                            Column(
                                Modifier.fillMaxWidth()
                                    .clip(CardShape)
                                    .background(colors.surface)
                                    .border(1.dp, colors.outlineVariant, CardShape),
                            ) {
                                data.intervals.forEachIndexed { index, interval ->
                                    if (index > 0) HorizontalDivider(color = colors.outlineVariant)
                                    val title = CareIntervalTexts.intervalTitle(resources, interval, ownById, feedById, language)
                                    val detail = CareIntervalTexts.intervalDetail(resources, interval, data.plants, data.places, ownById, language)
                                    IntervalListRow(
                                        title = title,
                                        detail = detail,
                                        canEdit = canEdit,
                                        onClick = { onOpen(interval.id) },
                                    )
                                }
                            }
                        }
                        if (canEdit) {
                            item(key = "add") {
                                Spacer(Modifier.height(16.dp))
                                Button(
                                    onClick = onAdd,
                                    shape = ControlShape,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.ci_add))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IntervalListRow(
    title: String,
    detail: String,
    canEdit: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .then(if (canEdit) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .semantics(mergeDescendants = true) {}
            .heightIn(min = 56.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
            )
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = colors.onSurfaceVariant,
            )
        }
        if (canEdit) {
            Icon(
                painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EmptyIntervalsCard(canEdit: Boolean, onAdd: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val borderColor = colors.outlineVariant
    Column(
        Modifier.fillMaxWidth()
            .clip(CardShape)
            .background(colors.surface)
            .drawWithCache {
                val stroke = Stroke(width = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f)))
                val radius = CornerRadius(12.dp.toPx())
                onDrawWithContent {
                    drawContent()
                    drawRoundRect(color = borderColor, cornerRadius = radius, style = stroke)
                }
            }
            .padding(horizontal = 16.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            stringResource(R.string.ci_empty_title),
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
        )
        Text(
            stringResource(R.string.ci_empty_text),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
        )
        if (canEdit) {
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = onAdd,
                shape = ControlShape,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.ci_add))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CareIntervalEditScreen(
    canEdit: Boolean,
    isNew: Boolean,
    editingId: String?,
    /** What the form was opened on, null for a new interval. */
    openedOn: OpenedInterval?,
    state: LoadState,
    draft: CareIntervalDraft?,
    onDraftChange: (CareIntervalDraft) -> Unit,
    controller: CareIntervalController,
    writer: CareIntervalWriter,
    language: String,
    clock: Clock,
    zone: TimeZone,
    onRetry: () -> Unit,
    onDone: () -> Unit,
    onCancel: () -> Unit,
    /** Closes the form without asking. */
    onLeave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val resources = LocalResources.current
    val locale = remember(language) { CareIntervalTexts.locale(language) }
    val names = remember(resources) { SubjectNames(resources) }
    val colors = MaterialTheme.colorScheme

    val saving = writer.busy
    // The write this form asked for, kept when the phone is turned
    val opening = rememberSaveable(editingId) { Uuid.random().toString() }
    var sent by rememberSaveable(editingId) { mutableStateOf<String?>(null) }
    var errors by remember { mutableStateOf<List<String>>(emptyList()) }
    var pickingMonthFor by remember { mutableStateOf<String?>(null) }
    val openedStart = remember(openedOn, zone) {
        openedOn?.let { RecordReader(zone).decode<CareInterval>(it.record.data)?.startsOn }
    }

    fun send(write: suspend () -> IntervalResult) {
        if (writer.busy) return
        errors = emptyList()
        val request = Uuid.random().toString()
        sent = request
        writer.run(request, write)
    }

    LaunchedEffect(writer.done) {
        val done = writer.done ?: return@LaunchedEffect
        if (done.request != sent) return@LaunchedEffect
        writer.taken()
        sent = null
        when (val result = done.result) {
            SaveIntervalResult.Saved, DeleteIntervalResult.Deleted -> onDone()
            SaveIntervalResult.Busy, DeleteIntervalResult.Busy -> Unit
            is SaveIntervalResult.Asked -> writer.question.ask(result.question)
            is SaveIntervalResult.Invalid -> {
                writer.question.hide()
                if (CareIntervalProblem.PickRoom in result.problems) draft?.let { onDraftChange(it.withoutRoom()) }
                errors = result.problems.map { CareIntervalTexts.problemText(resources, it) }
            }
            SaveIntervalResult.Failed -> errors = listOf(resources.getString(R.string.ci_save_failed))
            DeleteIntervalResult.Failed -> {
                errors = listOf(resources.getString(R.string.ci_delete_failed))
                draft?.let { onDraftChange(it.copy(confirmingDelete = false)) }
            }
        }
    }

    Column(modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.weight(1f).widthIn(max = PageWidth).fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            BackButton(stringResource(R.string.back), onCancel)
            Text(
                stringResource(if (isNew) R.string.ci_add else R.string.ci_edit_title),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineLarge,
                color = colors.onBackground,
            )

            when (state) {
                LoadState.Loading -> CircularProgressIndicator()
                LoadState.Failed -> ErrorRetry(stringResource(R.string.ci_load_failed), onRetry)
                is LoadState.Ready -> {
                    val data = state.data
                    val existing = editingId?.let { id -> data.intervals.firstOrNull { it.id == id } }
                    // One that was deleted elsewhere while its form was open keeps the form, so nothing typed is lost
                    if (!isNew && existing == null && draft == null) {
                        Text(
                            stringResource(R.string.ci_not_found),
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.onSurfaceVariant,
                        )
                    } else if (draft != null) {
                        val ownById = remember(data.ownKinds) { data.ownKinds.associateBy { it.id } }
                        val offReason = existing?.takeIf { CareIntervals.countsAsWatering(it, ownById) }?.let {
                            val ownName = it.ownKindId?.let { id -> ownById[id]?.name }.orEmpty()
                            stringResource(R.string.ci_off_edit, ownName)
                        }

                        if (errors.isNotEmpty()) {
                            // They are at the top, and the Save button is at the bottom
                            val card = remember { BringIntoViewRequester() }
                            LaunchedEffect(errors) { card.bringIntoView() }
                            Column(
                                Modifier.fillMaxWidth()
                                    .bringIntoViewRequester(card)
                                    .clip(CardShape)
                                    .background(colors.errorContainer)
                                    .border(1.dp, colors.error, CardShape)
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                for (error in errors) {
                                    Text(error, style = MaterialTheme.typography.bodyMedium, color = colors.onErrorContainer)
                                }
                            }
                        }

                        val save = { send {
                            val input = draft.toInput(draft.roomText).let { it.copy(plantIds = it.plantIds.sorted()) }
                            controller.save(openedOn, draft, language, writer.question.answers,
                                submissionKey(opening, Json.encodeToString(input)))
                        } }
                        if (offReason == null) {
                            val today = clock.now().toLocalDateTime(zone).date
                            val startsOn = existing?.startsOn ?: openedStart ?: today
                            val previewInterval = remember(
                                draft.kind, draft.ownKindId, draft.feedId, draft.everyValue, draft.unit,
                                draft.partOfYear, draft.fromMonth, draft.toMonth, draft.scope, draft.onlySemiHydro,
                                draft.roomText, draft.tag, draft.plantIds, startsOn, data.places,
                            ) {
                                draft.toPreviewInterval(startsOn, data.places).copy(notes = "")
                            }
                            val covered = remember(previewInterval, data.activePlants, data.places, language) {
                                CareIntervals.plantsIn(previewInterval, data.activePlants, data.places, language)
                            }
                            val firstDue = remember(previewInterval, data.activePlants, data.places, data.careLogs, zone) {
                                CareIntervals.firstDue(previewInterval, data.activePlants, data.places, data.careLogs, zone)
                            }

                            // 1. What
                            FormCard(stringResource(R.string.ci_what)) {
                                FlowRow(
                                    Modifier.group(stringResource(R.string.ci_what_comes_back)),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    for (kind in CareIntervalWrites.allowedKinds) {
                                        val picked = draft.ownKindId == null && draft.kind == kind
                                        SelectableChip(
                                            label = CareIntervalTexts.kindLabel(resources, kind),
                                            selected = picked,
                                            enabled = !saving,
                                            onClick = { onDraftChange(draft.pickKind(kind)) },
                                        )
                                    }
                                    for (own in data.selectableOwnKinds) {
                                        val picked = draft.ownKindId == own.id
                                        SelectableChip(
                                            label = own.name,
                                            selected = picked,
                                            enabled = !saving,
                                            onClick = { onDraftChange(draft.pickOwnKind(own)) },
                                        )
                                    }
                                }
                                Text(
                                    stringResource(R.string.ci_no_watering),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                                if (draft.isFeed) {
                                    Text(
                                        stringResource(R.string.ci_feed),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.onSurface,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        SelectableChip(
                                            label = stringResource(R.string.ci_any_feed),
                                            selected = draft.feedId == null,
                                            enabled = !saving,
                                            onClick = { onDraftChange(draft.copy(feedId = null)) },
                                        )
                                        for (feed in data.feeds) {
                                            SelectableChip(
                                                label = feed.name.orEmpty(),
                                                selected = draft.feedId == feed.id,
                                                enabled = !saving,
                                                onClick = { onDraftChange(draft.copy(feedId = feed.id)) },
                                            )
                                        }
                                    }
                                }
                            }

                            // 2. How often
                            FormCard(stringResource(R.string.ci_how_often)) {
                                OutlinedTextField(
                                    value = draft.everyText,
                                    onValueChange = { next ->
                                        if (next.length <= 4 && next.all { it.isDigit() }) {
                                            onDraftChange(draft.copy(everyText = next))
                                        }
                                    },
                                    label = { Text(stringResource(R.string.ci_every)) },
                                    singleLine = true,
                                    enabled = !saving,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.widthIn(min = 96.dp, max = 140.dp),
                                )
                                FlowRow(
                                    Modifier.group(stringResource(R.string.ci_unit)),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    for (unit in IntervalUnit.entries) {
                                        SelectableChip(
                                            label = CareIntervalTexts.unitLabel(resources, unit),
                                            selected = draft.unit == unit,
                                            enabled = !saving,
                                            role = Role.RadioButton,
                                            onClick = { onDraftChange(draft.copy(unit = unit)) },
                                        )
                                    }
                                }
                            }

                            // 3. When in the year
                            FormCard(stringResource(R.string.ci_when_in_year)) {
                                Row(
                                    Modifier.fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .toggleable(
                                            value = draft.partOfYear,
                                            enabled = !saving,
                                            role = Role.Switch,
                                            onValueChange = { onDraftChange(draft.copy(partOfYear = it)) },
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Text(
                                        stringResource(R.string.ci_part_of_year),
                                        Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    Switch(checked = draft.partOfYear, onCheckedChange = null, enabled = !saving)
                                }
                                if (draft.partOfYear) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        MonthButton(
                                            label = stringResource(R.string.ci_from),
                                            month = CareIntervalTexts.monthName(draft.fromMonth, locale),
                                            enabled = !saving,
                                            onClick = { pickingMonthFor = "from" },
                                        )
                                        MonthButton(
                                            label = stringResource(R.string.ci_to),
                                            month = CareIntervalTexts.monthName(draft.toMonth, locale),
                                            enabled = !saving,
                                            onClick = { pickingMonthFor = "to" },
                                        )
                                    }
                                    CareIntervalTexts.monthsText(resources, draft.fromMonth, draft.toMonth, locale, overNewYear = true)?.let { line ->
                                        Text(line, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                    }
                                } else {
                                    Text(
                                        stringResource(R.string.ci_all_year),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }

                            // 4. Covers
                            FormCard(stringResource(R.string.ci_covers)) {
                                val scopes = listOf(
                                    Triple(CareScope.PickedPlants, false, stringResource(R.string.ci_scope_pick)),
                                    Triple(CareScope.Room, false, stringResource(R.string.ci_scope_room)),
                                    Triple(CareScope.Tag, false, stringResource(R.string.ci_scope_tag)),
                                    Triple(CareScope.Everywhere, true, stringResource(R.string.ci_scope_semi_hydro)),
                                    Triple(CareScope.Everywhere, false, stringResource(R.string.ci_scope_all)),
                                )
                                FlowRow(
                                    Modifier.group(stringResource(R.string.ci_what_it_covers)),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    for ((value, semiHydro, label) in scopes) {
                                        val picked = draft.scope == value && draft.onlySemiHydro == semiHydro
                                        SelectableChip(
                                            label = label,
                                            selected = picked,
                                            enabled = !saving,
                                            onClick = { onDraftChange(draft.setScope(value, semiHydro)) },
                                        )
                                    }
                                }

                                when (draft.scope) {
                                    CareScope.Room -> RoomScopePicker(
                                        draft = draft,
                                        rooms = data.rooms,
                                        enabled = !saving,
                                        onDraftChange = onDraftChange,
                                    )
                                    CareScope.Tag -> {
                                        if (data.tags.isEmpty()) {
                                            Text(
                                                stringResource(R.string.ci_no_tags),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colors.onSurfaceVariant,
                                            )
                                        } else {
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                for (tag in data.tags) {
                                                    val picked = draft.tag.equals(tag, ignoreCase = true)
                                                    SelectableChip(
                                                        label = tag,
                                                        selected = picked,
                                                        enabled = !saving,
                                                        onClick = { onDraftChange(draft.copy(tag = tag)) },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    CareScope.PickedPlants -> {
                                        if (data.activePlants.isEmpty()) {
                                            Text(
                                                stringResource(R.string.ci_no_plants),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colors.onSurfaceVariant,
                                            )
                                        } else {
                                            val pickedSet = remember(draft.plantIds) { draft.plantIds.toHashSet() }
                                            LazyColumn(
                                                Modifier.fillMaxWidth().heightIn(max = 360.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                items(data.activePlants, key = { it.id }) { plant ->
                                                    val checked = plant.id in pickedSet
                                                    val plantName = names.plant(plant)
                                                    val location = data.places.nameOf(plant.placeId)
                                                    Row(
                                                        Modifier.fillMaxWidth()
                                                            .clip(CardShape)
                                                            .background(if (checked) colors.primaryContainer else colors.surface)
                                                            .border(1.dp, if (checked) colors.primary else colors.outlineVariant, CardShape)
                                                            .toggleable(
                                                                value = checked,
                                                                enabled = !saving,
                                                                role = Role.Checkbox,
                                                                onValueChange = { onDraftChange(draft.togglePlant(plant.id)) },
                                                            )
                                                            .heightIn(min = 48.dp)
                                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                    ) {
                                                        Checkbox(checked = checked, onCheckedChange = null, enabled = !saving)
                                                        Column(Modifier.weight(1f)) {
                                                            Text(
                                                                plantName.text,
                                                                style = if (plantName.italic) {
                                                                    MaterialTheme.typography.bodyLarge.copy(
                                                                        fontWeight = FontWeight.SemiBold,
                                                                        fontStyle = FontStyle.Italic,
                                                                    )
                                                                } else {
                                                                    MaterialTheme.typography.titleMedium
                                                                },
                                                                color = colors.onSurface,
                                                            )
                                                            if (location != null) {
                                                                Text(
                                                                    location,
                                                                    style = MaterialTheme.typography.bodySmall,
                                                                    color = colors.onSurfaceVariant,
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    CareScope.Everywhere -> {
                                        Text(
                                            stringResource(
                                                if (draft.onlySemiHydro) R.string.ci_semi_hydro_hint else R.string.ci_every_plant,
                                            ),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.onSurfaceVariant,
                                        )
                                    }
                                }

                                Text(
                                    stringResource(R.string.ci_covers_now, CareIntervalTexts.plantsCount(resources, covered.size)),
                                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onPrimaryContainer,
                                )
                            }

                            // 5. Notes
                            FormCard {
                                OutlinedTextField(
                                    value = draft.notes,
                                    onValueChange = { onDraftChange(draft.copy(notes = it)) },
                                    enabled = !saving,
                                    minLines = 3,
                                    label = { Text(stringResource(R.string.ci_notes)) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            // First due preview
                            if (firstDue != null) {
                                Text(
                                    CareIntervalTexts.firstDueText(resources, firstDue.first, firstDue.second, today, locale),
                                    Modifier.fillMaxWidth()
                                        .clip(CardShape)
                                        .background(colors.primaryContainer)
                                        .padding(12.dp),
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onPrimaryContainer,
                                )
                            }
                        } else {
                            Text(
                                offReason,
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.onSurfaceVariant,
                            )
                        }

                        NewerVersion(writer.question, remember(data, language) { CareIntervalWords(resources, data, language) },
                            enabled = canEdit && !saving, onBringBack = save, onLeave = onLeave)

                        // Actions / delete confirmation
                        if (draft.confirmingDelete) {
                            // It opens where the Delete button was, often at the bottom edge
                            val question = remember { BringIntoViewRequester() }
                            LaunchedEffect(question) { question.bringIntoView() }
                            Column(
                                Modifier.fillMaxWidth()
                                    .bringIntoViewRequester(question)
                                    .clip(CardShape)
                                    .background(colors.errorContainer)
                                    .border(1.dp, colors.error, CardShape)
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    stringResource(R.string.ci_delete_confirm),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onErrorContainer,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Button(
                                        onClick = { editingId?.let { id -> send { controller.delete(id) } } },
                                        enabled = canEdit && !saving,
                                        shape = ControlShape,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = colors.error,
                                            contentColor = colors.onError,
                                        ),
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.ci_delete))
                                    }
                                    TextButton(
                                        onClick = { onDraftChange(draft.copy(confirmingDelete = false)) },
                                        enabled = !saving,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.cancel))
                                    }
                                }
                            }
                        } else {
                            FlowRow(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (offReason == null) {
                                    Button(
                                        onClick = save,
                                        enabled = canEdit && !saving,
                                        shape = ControlShape,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(if (isNew) R.string.ci_add_button else R.string.ci_save))
                                    }
                                }
                                TextButton(
                                    onClick = onCancel,
                                    enabled = !saving,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.cancel))
                                }
                                if (existing != null) {
                                    OutlineButton(
                                        onClick = { onDraftChange(draft.copy(confirmingDelete = true)) },
                                        enabled = canEdit && !saving,
                                        color = colors.error,
                                    ) {
                                        Text(stringResource(R.string.ci_delete))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        // Under the form and not in it, so it is seen wherever the form is scrolled to
        if (!canEdit && draft != null) {
            Text(
                stringResource(R.string.ci_not_allowed),
                Modifier.widthIn(max = PageWidth).fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyLarge, color = colors.error,
            )
        }
    }

    val monthTarget = pickingMonthFor
    if (monthTarget != null && draft != null) {
        val currentMonth = if (monthTarget == "from") draft.fromMonth else draft.toMonth
        MonthPickerDialog(
            title = stringResource(if (monthTarget == "from") R.string.ci_from else R.string.ci_to),
            selected = currentMonth,
            locale = locale,
            onPick = { month ->
                onDraftChange(
                    if (monthTarget == "from") draft.copy(fromMonth = month) else draft.copy(toMonth = month),
                )
                pickingMonthFor = null
            },
            onDismiss = { pickingMonthFor = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoomScopePicker(
    draft: CareIntervalDraft,
    rooms: List<app.stikling.core.rooms.Room>,
    enabled: Boolean,
    onDraftChange: (CareIntervalDraft) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val pickedRoom = draft.pickedRoom
    val pickedSpot = draft.pickedSpot
    val roomNames = buildList {
        rooms.forEach { add(it.name) }
        if (!draft.typingRoom && pickedRoom != null && none { it.equals(pickedRoom, ignoreCase = true) }) {
            add(pickedRoom)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            stringResource(R.string.ci_room),
            style = MaterialTheme.typography.labelLarge,
            color = colors.onSurface,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SelectableChip(
                label = stringResource(R.string.ci_room_no_room),
                selected = draft.roomText == null && !draft.typingRoom,
                enabled = enabled,
                onClick = {
                    onDraftChange(draft.copy(roomText = null, typingRoom = false, typingSpot = false, roomDraft = ""))
                },
            )
            for (room in roomNames) {
                SelectableChip(
                    label = room,
                    selected = !draft.typingRoom && room.equals(pickedRoom, ignoreCase = true),
                    enabled = enabled,
                    onClick = {
                        onDraftChange(draft.copy(roomText = room, typingRoom = false, typingSpot = false, roomDraft = ""))
                    },
                )
            }
            SelectableChip(
                label = stringResource(R.string.ci_room_new),
                selected = draft.typingRoom,
                enabled = enabled,
                onClick = {
                    onDraftChange(draft.copy(roomText = null, typingRoom = true, typingSpot = false, roomDraft = ""))
                },
            )
        }
        if (draft.typingRoom) {
            OutlinedTextField(
                value = draft.roomDraft,
                onValueChange = { typed ->
                    val cleaned = typed.trim().ifEmpty { null }
                    onDraftChange(draft.copy(roomDraft = typed, roomText = cleaned))
                },
                label = { Text(stringResource(R.string.ci_room_new_label)) },
                placeholder = { Text(stringResource(R.string.ci_room_placeholder)) },
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (pickedRoom != null) {
            val spotNames = buildList {
                rooms.firstOrNull { it.name.equals(pickedRoom, ignoreCase = true) }
                    ?.spots?.forEach { add(it.name) }
                if (!draft.typingSpot && pickedSpot != null && none { it.equals(pickedSpot, ignoreCase = true) }) {
                    add(pickedSpot)
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SelectableChip(
                    label = stringResource(R.string.ci_spot_anywhere, pickedRoom),
                    selected = pickedSpot == null && !draft.typingSpot,
                    enabled = enabled,
                    onClick = {
                        onDraftChange(draft.copy(roomText = pickedRoom, typingRoom = false, typingSpot = false, roomDraft = ""))
                    },
                )
                for (spot in spotNames) {
                    SelectableChip(
                        label = spot,
                        selected = !draft.typingSpot && spot.equals(pickedSpot, ignoreCase = true),
                        enabled = enabled,
                        onClick = {
                            onDraftChange(
                                draft.copy(
                                    roomText = "$pickedRoom / $spot",
                                    typingRoom = false,
                                    typingSpot = false,
                                    roomDraft = "",
                                ),
                            )
                        },
                    )
                }
                SelectableChip(
                    label = stringResource(R.string.ci_spot_new),
                    selected = draft.typingSpot,
                    enabled = enabled,
                    onClick = {
                        onDraftChange(draft.copy(roomText = pickedRoom, typingRoom = false, typingSpot = true, roomDraft = ""))
                    },
                )
            }
            if (draft.typingSpot) {
                OutlinedTextField(
                    value = draft.roomDraft,
                    onValueChange = { typed ->
                        val cleaned = typed.trim().ifEmpty { null }
                        val combined = if (cleaned == null) pickedRoom else "$pickedRoom / $cleaned"
                        onDraftChange(draft.copy(roomDraft = typed, roomText = combined))
                    },
                    label = { Text(stringResource(R.string.ci_spot_new_label)) },
                    placeholder = { Text(stringResource(R.string.ci_spot_placeholder)) },
                    singleLine = true,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Text(
            stringResource(R.string.ci_spot_hint),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
}

/** A set of choices a screen reader names before reading them. */
private fun Modifier.group(label: String): Modifier =
    selectableGroup().semantics { contentDescription = label }

@Composable
private fun FormCard(title: String? = null, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth()
            .clip(CardShape)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, CardShape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (title != null) Text(
            title,
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
        )
        content()
    }
}

@Composable
private fun SelectableChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    role: Role = Role.Button,
) {
    val colors = MaterialTheme.colorScheme
    // A pill on one line, and still tidy when large text takes two
    val shape = RoundedCornerShape(24.dp)
    Row(
        Modifier.clip(shape)
            .background(if (selected) colors.primaryContainer else colors.surface)
            .border(1.dp, if (selected) colors.primary else colors.outlineVariant, shape)
            .selectable(selected = selected, enabled = enabled, role = role, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (selected) {
            Icon(
                painterResource(R.drawable.ic_check),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = colors.onPrimaryContainer,
            )
        }
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (selected) colors.onPrimaryContainer else colors.onSurface,
        )
    }
}

@Composable
private fun MonthButton(label: String, month: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = ControlShape,
        border = BorderStroke(1.dp, colors.outlineVariant),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurface),
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Text("$label: $month")
    }
}

@Composable
private fun MonthPickerDialog(
    title: String,
    selected: Int,
    locale: java.util.Locale,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (month in 1..12) {
                    val picked = month == selected
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(ControlShape)
                            .background(if (picked) colors.primaryContainer else colors.surface)
                            .selectable(selected = picked, role = Role.RadioButton) { onPick(month) }
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (picked) {
                            Icon(
                                painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = colors.onPrimaryContainer,
                            )
                        }
                        Text(
                            CareIntervalTexts.monthName(month, locale),
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (picked) colors.onPrimaryContainer else colors.onSurface,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun BackButton(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        contentPadding = ButtonDefaults.TextButtonContentPadding,
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = null, Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text(label)
    }
}

@Composable
private fun ErrorRetry(message: String, onRetry: () -> Unit) {
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            message,
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.error,
        )
        OutlineButton(stringResource(R.string.ci_try_again), onRetry)
    }
}
