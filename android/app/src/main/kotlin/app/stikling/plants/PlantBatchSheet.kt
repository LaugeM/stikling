package app.stikling.plants

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.CollectionView
import app.stikling.FormSheet
import app.stikling.plantform.GuardForm
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.model.PlantStatus
import app.stikling.core.fields.FieldKind
import app.stikling.core.care.WateringForm
import app.stikling.core.plants.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.WateringForms
import app.stikling.core.today.WriteContext
import app.stikling.core.storage.RecordKey
import app.stikling.core.sync.RecordKinds
import app.stikling.today.SubjectNames
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlinx.serialization.json.Json

internal inline fun <reified T : Any> jsonSaver() = Saver<T, String>(
    save = { Json.encodeToString(it) }, restore = { Json.decodeFromString<T>(it) },
)

private enum class Action(val label: Int, val logKind: String? = null) {
    Care(R.string.list_care, RecordKinds.careLogs.name), Note(R.string.list_note, RecordKinds.timeline.name), Tags(R.string.list_tagsadd),
    Spare(R.string.plantlist_extra_forswap), Field(R.string.list_field), Move(R.string.list_move), Status(R.string.list_setstatus),
}

@Composable
internal fun PlantBatchSheet(
    app: StiklingApplication, view: CollectionView, list: PlantList, selection: PlantSelection,
    close: () -> Unit, openPlant: (String) -> Unit, retryLoad: (() -> Unit)?, saved: (BatchResult) -> Unit,
) {
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val active = sync.active ?: return
    if (active.space != view.space || !active.canLog || !active.canEdit && !selection.quick) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val language = stringResource(R.string.today_language)
    val zone = TimeZone.currentSystemDefault()
    val today = Clock.System.todayIn(zone)
    val scope = rememberCoroutineScope()
    val versions = selection.versions
    val rows = remember(list, versions) { list.rows.filter { it.plant.id in versions } }
    var action by rememberSaveable { mutableStateOf(Action.Move.takeIf { selection.move }) }
    var problem by remember { mutableStateOf<SaveProblem?>(null) }
    var running by remember { mutableStateOf(false) }
    var submitted by rememberSaveable(view.space.id) { mutableStateOf<String?>(null) }
    val busy = running || submitted != null
    val formId = rememberSaveable { "plant-batch|" + Uuid.random() }
    val guard = BatchGuard(formId, view.space.id, busy, retryLoad, close)
    var checkFailed by remember { mutableStateOf(false) }
    if (!running && !checkFailed) submitted?.let { id ->
        LaunchedEffect(id) {
            try {
                val kind = action?.logKind ?: RecordKinds.pestTreatments.name.takeIf { selection.inside }
                if (kind != null && app.records.open().batchSaved(RecordKey(view.space, kind, id)))
                    saved(BatchResult(emptyList(), versions.size))
                else submitted = null
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { checkFailed = true }
        }
    }
    if (checkFailed) AlertDialog(onDismissRequest = close,
        text = { Text(stringResource(R.string.plants_failed)) },
        confirmButton = { TextButton({ checkFailed = false }) { Text(stringResource(R.string.plants_retry)) } },
        dismissButton = { TextButton(close) { Text(stringResource(R.string.list_back)) } })
    var retry by remember { mutableStateOf<Pair<PlantBatch, Map<String, String>>?>(null) }
    fun write(batch: PlantBatch, expected: Map<String, String> = versions) {
        if (running || submitted != null || retryLoad != null) return
        running = true
        val firstId = when (batch) {
            is PlantBatch.Care, is PlantBatch.Note, PlantBatch.Checked -> Uuid.random().toString()
            else -> null
        }
        submitted = firstId
        problem = null
        scope.launch {
            try {
                val store = app.records.open()
                val (_, result) = store.saveSelectedPlants(
                    context = { WriteContext(view.space, Clock.System.now(), zone, active.personId) { Uuid.random().toString() } },
                    person = active.person, role = if (active.canEdit) CollectionRole.Editor else CollectionRole.Helper,
                    versions = expected, action = batch, danish = language == "da", quick = selection.quick, firstId = firstId,
                    isCurrent = { app.sync.state.value.active == active }, saved = { app.sync.localWrite(active) },
                )
                saved(result)
                submitted = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: SelectionChanged) {
                submitted = null // The decision is raised before anything was written; Apply must work immediately.
                retry = e.action to e.current
            } catch (_: SelectionGone) {
                submitted = null
                problem = SaveProblem.PlantGone
            } catch (_: IllegalArgumentException) {
                problem = SaveProblem.Refused
            } catch (_: Exception) {
                problem = SaveProblem.Failed
            } finally { running = false }
        }
    }
    if (retryLoad == null) retry?.let { (batch, current) ->
        AlertDialog(onDismissRequest = { retry = null }, text = { Text(stringResource(R.string.list_newer)) },
            confirmButton = { TextButton({ retry = null; write(batch, current) }) { Text(stringResource(R.string.list_confirm)) } },
            dismissButton = { TextButton({ retry = null }) { Text(stringResource(R.string.list_back)) } })
    }
    val chosen = action
    when {
        chosen == null -> {
            if (guard.paused(changed = false)) return
            if (selection.quick) {
                val row = rows.singleOrNull()
                if (row == null) { LaunchedEffect(Unit) { close() }; return }
                PlantRowQuickSheet(SubjectNames(app.resources).plant(row.plant).text, close,
                    water = { action = Action.Care }, note = { action = Action.Note },
                    openPlant = { close(); openPlant(row.plant.id) })
                return
            }
            val title = stringResource(if (selection.inside) R.string.list_inside else R.string.list_actions, versions.size)
            ListSheet(title, close, busy) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    if (selection.inside) {
                        TextButton({ write(PlantBatch.Quarantine) }, enabled = !busy) { Text(stringResource(R.string.list_quarantine)) }
                        TextButton({ write(PlantBatch.Checked) }, enabled = !busy) { Text(stringResource(R.string.list_checked)) }
                        if (problem != null) ProblemLine(stringResource(R.string.list_failed))
                    } else for (item in Action.entries) {
                        TextButton({ action = item }) { Text(stringResource(item.label)) }
                    }
                }
            }
        }
        chosen == Action.Spare -> {
            if (guard.paused(changed = false)) return
            SpareBatchSheet(versions.size, busy, problem, close) { write(PlantBatch.Spare(it)) }
        }
        chosen == Action.Care -> {
            var failed by remember { mutableStateOf(false) }
            val options by produceState<Pair<WateringForm, CareChoices>?>(null, list) {
                try {
                    value = PlantReader(app.records.open(), view.space, zone).batchCare(rows, list.places, language)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { failed = true }
            }
            val (watering, choices) = options ?: run {
                if (guard.paused(changed = null)) return
                ListSheet(stringResource(chosen.label), close) {
                    if (failed) ProblemLine(stringResource(R.string.plants_failed)) else CircularProgressIndicator()
                }
                return
            }
            val kind = WateringForms.doneKind(watering)
            val initial = CareForm(kind.name, kind, danish = language == "da")
            var form by rememberSaveable(stateSaver = jsonSaver<CareForm>()) { mutableStateOf(initial) }
            val changed = form != initial
            if (guard.paused(changed)) return
            BatchCareSheet(form, watering, choices, today, DiaryText(app.resources, language), busy, problem,
                { form = it }, close, { write(PlantBatch.Care(form.entry(today))) }, hold = true, changed = changed,
                addOwn = remember(app, active, language) { app.careKindAdder(active, language) })
        }
        else -> BatchFields(chosen, list, rows, selection.companions, guard, problem, close) { write(it) }
    }
}

/** Keep the draft in its caller while a write or a failed refresh replaces the editable controls. */
private class BatchGuard(
    val id: String, val space: String, val busy: Boolean, val retryLoad: (() -> Unit)?, val close: () -> Unit,
) {
    @Composable
    fun paused(changed: Boolean?): Boolean {
        GuardForm(id, space, makes = null, unsaved = changed, photos = false, leave = close, saving = busy)
        if (!busy && retryLoad == null) return false
        FormSheet(close, changed = changed == true, saving = busy) {
            if (busy) CircularProgressIndicator(Modifier.padding(24.dp))
            else Retry(R.string.plants_failed, checkNotNull(retryLoad))
        }
        return true
    }
}

@Composable
private fun BatchFields(action: Action, list: PlantList, rows: List<PlantRow>, companions: Map<String, String>,
                        guard: BatchGuard, problem: SaveProblem?,
                        close: () -> Unit, save: (PlantBatch) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var newPlace by rememberSaveable { mutableStateOf("") }
    var fieldId by rememberSaveable { mutableStateOf<String?>(null) }
    var clear by rememberSaveable { mutableStateOf(false) }
    var status by rememberSaveable { mutableStateOf<PlantStatus?>(null) }
    var pots by rememberSaveable { mutableStateOf<String?>(null) }
    val field = list.fields.find { it.id == fieldId }
    val words = listWords()
    val leaving = status in listOf(PlantStatus.Sold, PlantStatus.GivenAway)
    val askPots = leaving && rows.any { it.innerPot || it.outerPot }
    var pickedTags by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val tags = batchTags(pickedTags, text)
    val batch = when (action) {
        Action.Note -> PlantBatch.Note(text).takeIf { text.isNotBlank() }
        Action.Tags -> PlantBatch.Tags(tags).takeIf { tags.isNotEmpty() }
        Action.Field -> PlantBatch.Field(fieldId, text.takeUnless { clear })
            .takeIf { (fieldId == null || field != null) && (clear || text.isNotBlank()) }
        Action.Status -> status?.let { PlantBatch.Status(it, pots ?: "None", companions) }.takeIf { !askPots || pots != null }
        Action.Move -> if (newPlace.isNotBlank()) PlantBatch.Move(newPlace, typed = true) else PlantBatch.Move(text).takeIf { list.places.find(text) != null }
        Action.Care, Action.Spare -> error("separate action sheet")
    }
    val changed = pickedTags.isNotEmpty() || text.isNotEmpty() || newPlace.isNotBlank() || clear || status != null || fieldId != null
    if (guard.paused(changed)) return
    Sheet(stringResource(action.label), stringResource(R.string.list_apply), batch != null, guard.busy, problem, close,
        { batch?.let(save) }, changed = changed, holds = true) {
        when (action) {
            Action.Status -> {
                Choices(R.string.list_col_status) {
                    for (option in PlantStatus.entries) Choice(status == option,
                        stringResource(if (option == PlantStatus.Active) R.string.list_active else statusLabel(option))) {
                        status = option
                        pots = null
                    }
                }
                if (askPots) Choices(R.string.list_potquestion) {
                    Choice(pots == "None", stringResource(R.string.list_nonepots)) { pots = "None" }
                    if (rows.any { it.innerPot })
                        Choice(pots == "Inner", stringResource(R.string.list_innerpots)) { pots = "Inner" }
                    if (rows.any { it.outerPot }) Choice(pots == "All", stringResource(R.string.list_allpots)) { pots = "All" }
                }
            }
            Action.Move -> {
                val places = list.places.currentRooms.flatMap { room -> listOf(room) + list.places.spotsIn(room.id) }
                    .sortedBy { list.places.nameOf(it.id) }
                if (places.isNotEmpty()) FilterChoices(stringResource(R.string.list_destination), places, places.filter { it.id == text },
                    { list.places.nameOf(it.id).orEmpty() }) { text = it.id; newPlace = "" }
                OutlinedTextField(newPlace, { newPlace = it; text = "" }, singleLine = true,
                    label = { Text(stringResource(R.string.list_newplace)) })
            }
            Action.Field -> {
                FilterChoices(stringResource(R.string.list_field), listOf(null) + list.fields.map { it.id }, listOf(fieldId),
                    { id -> list.fields.find { it.id == id }?.name ?: words.text(R.string.list_raised) }) {
                    fieldId = it
                    text = ""
                    clear = false
                }
                Choice(clear, stringResource(R.string.list_emptyvalue)) { clear = !clear }
                if (!clear) {
                    val values = if (fieldId == null) listOf("NurseryGrown", "TissueCulture", "Seed", "Cutting", "WildCollected")
                        else field?.choices.orEmpty()
                    if (values.isNotEmpty()) {
                        val picked = text.lines().filter(String::isNotEmpty)
                        val many = field?.severalPicks == true
                        FilterChoices(stringResource(R.string.list_valuebox), values, picked,
                            { if (fieldId == null) words.choice("raisedAs", it) else it }, multiple = many) {
                            text = if (!many) it else (if (it in picked) picked - it else picked + it).joinToString("\n")
                        }
                    } else OutlinedTextField(text, { text = it }, label = {
                        Text(stringResource(if (field?.kind == FieldKind.Date) R.string.list_datevalue else R.string.list_valuebox))
                    })
                }
            }
            else -> {
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), minLines = 2,
                    label = { Text(stringResource(if (action == Action.Tags) R.string.list_taghint else action.label)) })
                if (action == Action.Tags && list.tags.isNotEmpty())
                    FilterChoices(stringResource(R.string.list_tags), list.tags, pickedTags, { it }, multiple = true) {
                        pickedTags = if (it in pickedTags) pickedTags - it else pickedTags + it
                    }
            }
        }
    }
}
