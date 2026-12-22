package app.stikling.propagations

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.model.PropagationType
import app.stikling.core.plants.PlantReader
import app.stikling.plants.PlantProfile
import app.stikling.today.SubjectNames
import app.stikling.core.propagations.*
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

@Composable
internal fun PropagationRoute(view: CollectionView, empty: @Composable () -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    // Discard the selection, search, loaded records and decoded images together on a switch.
    key(view.space.id) {
        var selected by rememberSaveable { mutableStateOf<String?>(null) }
        var search by rememberSaveable { mutableStateOf("") }
        var progress by rememberSaveable { mutableStateOf(Progress.Active) }
        val state = rememberLazyListState()
        val scope = rememberCoroutineScope()
        val back = { selected = null }
        BackHandler(enabled = selected != null, onBack = back)
        var refresh by remember { mutableIntStateOf(0) }
        LifecycleEventEffect(Lifecycle.Event.ON_START) { refresh++ }
        val language = stringResource(R.string.today_language)
        val resources = LocalResources.current
        val text = remember(resources, language) { PropagationText(resources) }
        val actions: PropagationActionsViewModel = viewModel(factory = PropagationActionsViewModel.Factory)
        val status by app.sync.state.collectAsStateWithLifecycle()
        // The two can arrive in different frames while the account changes
        val active = status.active?.takeIf { it.space == view.space }
        var plant by rememberSaveable { mutableStateOf<String?>(null) }
        BackHandler(enabled = plant != null) { plant = null }
        val made = plant
        if (made == null) PropagationSheets(actions, view, text)
        if (made != null) {
            key(view.revision, language) { MadePlant(made, view, language) { plant = null } }
        } else {
            val zone = remember { TimeZone.currentSystemDefault() }
            // What is on screen stays while it is read again, so a save doesn't lose the place
            Load(Triple(view.revision, refresh, language), {
                val loader = PropagationLoader(app.records.open(), view.space, zone)
                loader to loader.load(Clock.System.now().toLocalDateTime(zone).date, language)
            }) { (loader, list) ->
                if (list.isEmpty) {
                    LaunchedEffect(Unit) { selected = null }
                    empty()
                    return@Load
                }
                val rows = remember(list, progress, search) { list.filter(progress, search) }
                val batch = remember(list, selected) { list.filter(Progress.All).find { it.id == selected } }
                val photos = remember { LocalPhotos(app.media, view.space, zone) { app.sync.fetchFullPhoto(view.space, it) } }
                BoxWithConstraints(Modifier.widthIn(max = 1200.dp).fillMaxSize()) {
                    val split = maxWidth >= 840.dp && selected != null
                    Row(Modifier.align(Alignment.TopCenter).widthIn(max = if (split) 1200.dp else 660.dp).fillMaxSize()) {
                        if (selected == null || split) {
                            BatchList(rows, search, progress, selected, state, text, photos,
                                Modifier.weight(1f),
                                onFilter = { query, filter ->
                                    search = query
                                    progress = filter
                                    scope.launch { state.scrollToItem(0) }
                                },
                                onOpen = { selected = it })
                        }
                        if (selected != null) {
                            if (split) VerticalDivider()
                            key(selected) {
                                Column(Modifier.weight(1.2f)) {
                                    TextButton(onClick = back, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.back))
                                    }
                                    if (batch == null) {
                                        Text(stringResource(R.string.prop_det_not_found), Modifier.padding(16.dp))
                                    } else {
                                        Load(batch, { loader.history(batch) }) { history ->
                                            BatchProfile(batch, history, text, photos, ProfileActions(
                                                canLog = active?.canLog == true,
                                                canEdit = active?.canEdit == true,
                                                notice = actions.notice?.takeIf { it.batchId == batch.id },
                                                open = { actions.open(it, batch.id, view.space) },
                                                openPlant = { plant = it },
                                                dismissNotice = actions::dismissNotice,
                                            ))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A plant the pot up made, shown where the person already is. Back returns to the propagation. */
@Composable
private fun MadePlant(id: String, view: CollectionView, language: String, close: () -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    Load(Unit, {
        val reader = PlantReader(app.records.open(), view.space, TimeZone.currentSystemDefault())
        reader to reader.load(language)
    }) { (reader, plants) ->
        val row = plants.rows.firstOrNull { it.plant.id == id }
        if (row == null) {
            Column {
                TextButton(onClick = close) { Text(stringResource(R.string.back)) }
                Text(stringResource(R.string.plants_missing), Modifier.padding(16.dp))
            }
        } else {
            val names = remember(language) { SubjectNames(app.resources) }
            PlantProfile(row, names, reader, app.media, view.space, { app.sync.fetchFullPhoto(view.space, it) }, close)
        }
    }
}

@Composable
private fun <T : Any> Load(version: Any, read: suspend () -> T, content: @Composable (T) -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(version, attempt) {
        if (result?.isFailure == true) result = null
        result = try {
            Result.success(withContext(Dispatchers.Default) { read() })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
    val data = result?.getOrNull()
    when {
        data != null -> content(data)
        result == null -> Text(stringResource(R.string.prop_list_loading), Modifier.padding(16.dp))
        else -> Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.prop_error))
            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.prop_retry)) }
        }
    }
}

@Composable
private fun BatchList(
    rows: List<Batch>, search: String, progress: Progress, selected: String?,
    state: LazyListState, text: PropagationText, photos: LocalPhotos, modifier: Modifier,
    onFilter: (String, Progress) -> Unit, onOpen: (String) -> Unit,
) {
    LazyColumn(modifier, state = state, contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text(stringResource(R.string.prop_list_title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineLarge)
        }
        item {
            OutlinedTextField(search, { onFilter(it, progress) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.prop_list_search_label)) }, singleLine = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (value in Progress.entries) {
                    FilterChip(progress == value, { onFilter(search, value) }, modifier = Modifier.heightIn(min = 48.dp),
                        label = { Text(stringResource(when (value) {
                            Progress.Active -> R.string.prop_list_progress_active
                            Progress.Finished -> R.string.prop_list_progress_finished
                            Progress.All -> R.string.prop_list_progress_all
                        })) })
                }
            }
        }
        if (rows.isEmpty()) item {
            Text(stringResource(when {
                search.isNotBlank() -> R.string.prop_list_no_match
                progress == Progress.Active -> R.string.prop_list_nothing_in_progress
                else -> R.string.prop_list_none_finished
            }))
            if (search.isNotBlank()) TextButton(onClick = { onFilter("", progress) }) {
                Text(stringResource(R.string.prop_list_clear_search))
            }
        }
        items(rows, key = { it.id }) { row ->
            Surface(onClick = { onOpen(row.id) }, shape = MaterialTheme.shapes.large,
                color = if (selected == row.id) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    row.cover?.let { photos.Show(it, row.displayName, Modifier.size(64.dp), thumbnail = true) }
                    Identity(row, text, Modifier.weight(1f), compact = true)
                }
            }
        }
    }
}

@Composable
internal fun Identity(batch: Batch, text: PropagationText, modifier: Modifier, compact: Boolean) {
    val p = batch.propagation
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val style = MaterialTheme.typography
        val accent = MaterialTheme.colorScheme.onPrimaryContainer
        val number = batch.number?.let { stringResource(R.string.prop_number, it) }
        Text(listOfNotNull(number, batch.displayName).joinToString(" "),
            if (compact) Modifier else Modifier.semantics { heading() },
            style = if (compact) style.titleLarge else style.headlineLarge,
            maxLines = if (compact) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
        if (!p.nickname.isNullOrBlank()) batch.botanical?.let { Text(it, style = style.bodyMedium) }
        batch.parent?.let {
            Text(stringResource(if (batch.probably) R.string.prop_probably else R.string.prop_card_from, it),
                style = style.bodyMedium)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            if (p.isActive) batch.days?.let { days ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(days.toString(), style = if (compact) style.headlineMedium else style.headlineLarge, color = accent)
                    Text(stringResource(if (days == 1) R.string.prop_thumb_day_one else R.string.prop_thumb_day_other),
                        style = style.bodyMedium, color = accent)
                }
            }
            Text(text.stage(batch.stage, p.type == PropagationType.Seed), style = style.labelLarge, color = accent)
        }
        Text(text.summary(batch), style = style.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
