package app.stikling.plants

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.CollectionView
import app.stikling.FirstRunCard
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.model.PlantStatus
import app.stikling.core.plants.*
import app.stikling.propagations.PropagationRoute
import app.stikling.rooms.RoomsScreen
import app.stikling.today.SubjectNames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json

private val querySaver = Saver<PlantQuery, String>(
    save = { Json.encodeToString(it) }, restore = { Json.decodeFromString(it) },
)

private val pagesSaver = Saver<List<String>, String>(
    save = { it.joinToString("\n") }, restore = { saved -> saved.lines().filter { it.isNotEmpty() } },
)

@Composable
internal fun PlantsScreen(app: StiklingApplication, view: CollectionView) {
    var query by rememberSaveable(stateSaver = querySaver) { mutableStateOf(PlantQuery()) }
    var grid by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    // The open pages, the last one shown: a plant, or the room or propagation its page led to
    var pages by rememberSaveable(stateSaver = pagesSaver) { mutableStateOf(emptyList()) }
    val scroll = rememberLazyGridState()
    val language = stringResource(R.string.today_language)
    val names = remember(language) { SubjectNames(app.resources) }
    // An open page keeps where it was read to and what was typed on it while another one is on top
    val holder = rememberSaveableStateHolder()
    val top = "${pages.size}|${pages.lastOrNull()}"
    val back = {
        holder.removeState(top)
        pages = pages.dropLast(1)
    }
    BackHandler(enabled = pages.isNotEmpty(), onBack = back)
    var attempt by remember { mutableIntStateOf(0) }

    // A changed space or revision discards the old load, including its images, before drawing again.
    key(view, language, attempt) {
        var plants by remember { mutableStateOf<PlantList?>(null) }
        var failed by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            try {
                val reader = PlantReader(app.records.open(), view.space, TimeZone.currentSystemDefault())
                plants = withContext(Dispatchers.Default) { reader.load(language) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
        val list = plants
        when {
            // The list stays read behind an open page, so it is there on the way back
            pages.isNotEmpty() -> Unit
            failed -> Retry(R.string.plants_failed) { attempt++ }
            list == null -> CircularProgressIndicator(Modifier.padding(32.dp))
            else -> {
                LaunchedEffect(list) {
                    if (query.room != null && list.rooms.none { it.id == query.room }) query = query.copy(room = null)
                }
                val visible = remember(list, query) { list.filter(query) }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(if (grid) 144.dp else 320.dp),
                    state = scroll,
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.widthIn(max = 1240.dp).fillMaxSize().imePadding(),
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.plants), Modifier.semantics { heading() },
                                    style = MaterialTheme.typography.headlineLarge)
                                if (list.rows.isNotEmpty()) Meta(pluralStringResource(
                                    R.plurals.today_plants, visible.size, visible.size.toString(),
                                ))
                            }
                            if (list.rows.isNotEmpty()) {
                                TextButton(onClick = { grid = !grid }) {
                                    Text(stringResource(if (grid) R.string.plants_list else R.string.plants_grid))
                                }
                            }
                        }
                    }
                    if (list.rows.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            FirstRunCard(stringResource(R.string.plants_title), stringResource(R.string.plants_text))
                        }
                    } else {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Filters(list, query, expanded, { expanded = !expanded }) { query = it }
                        }
                        if (visible.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                            Column {
                                Text(stringResource(R.string.plants_no_match))
                                TextButton(onClick = { query = PlantQuery(status = PlantGroup.All) }) {
                                    Text(stringResource(R.string.plants_clear))
                                }
                            }
                        }
                        items(visible, key = { it.plant.id }) { row ->
                            Surface(
                                onClick = { pages = listOf("plant:${row.plant.id}") },
                                shape = MaterialTheme.shapes.medium,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            ) {
                                val name = names.plant(row.plant)
                                if (grid) {
                                    Column {
                                        LocalPhoto(app.media, view.space, row.cover, name.text,
                                            Modifier.fillMaxWidth().aspectRatio(1f))
                                        Identity(row, names, Modifier.padding(12.dp))
                                    }
                                } else {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        LocalPhoto(app.media, view.space, row.cover, name.text, Modifier.size(64.dp))
                                        Identity(row, names, Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val page = pages.lastOrNull() ?: return
    holder.SaveableStateProvider(top) { OpenPage(app, view, page, back) { pages = pages + it } }
}

@Composable
private fun OpenPage(app: StiklingApplication, view: CollectionView, page: String, back: () -> Unit, open: (String) -> Unit) {
    val id = page.substringAfter(':')
    when (page.substringBefore(':')) {
        "plant" -> {
            val sync by app.sync.state.collectAsStateWithLifecycle()
            // For a moment after a change of collection the two can differ
            val active = sync.active?.takeIf { it.space == view.space }
            if (active == null) CircularProgressIndicator(Modifier.padding(32.dp))
            else PlantPageRoute(app, id, active, view.revision, PlantLinks(back, { open("plant:$it") }, { open("room:$it") }, { open("propagation:$it") }))
        }
        "room" -> RoomsScreen(view, back, start = id)
        else -> PropagationRoute(view, start = id, onBack = back) { Text(stringResource(R.string.prop_det_not_found), Modifier.padding(16.dp)) }
    }
}

@Composable
private fun Filters(
    plants: PlantList, query: PlantQuery, expanded: Boolean, toggle: () -> Unit, update: (PlantQuery) -> Unit,
) {
    var roomsOpen by remember { mutableStateOf(false) }
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                query.search.orEmpty(), { update(query.copy(search = it)) },
                Modifier.weight(1f), singleLine = true,
                label = { Text(stringResource(R.string.plants_search)) },
            )
            FilterChip(selected = expanded, onClick = toggle, label = { Text(stringResource(R.string.plants_filters)) })
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (group in PlantGroup.entries) {
                val label = when (group) {
                    PlantGroup.Active -> R.string.plants_status_active
                    PlantGroup.Gone -> R.string.plants_gone
                    PlantGroup.All -> R.string.plants_all
                }
                FilterChip(query.status == group, { update(query.copy(status = group, goneAs = null)) },
                    { Text(stringResource(label)) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (query.status == PlantGroup.Gone) {
                for (kind in listOf(PlantStatus.Died, PlantStatus.GivenAway, PlantStatus.Sold)) {
                    val picked = query.goneAs == kind
                    FilterChip(picked, { update(query.copy(goneAs = if (picked) null else kind)) },
                        { Text(stringResource(statusLabel(kind))) })
                }
            }
            if ((expanded && plants.rooms.isNotEmpty()) || query.room != null) {
                Box {
                    val picked = plants.rooms.find { it.id == query.room }
                    FilterChip(query.room != null, { roomsOpen = true },
                        { Text(picked?.name ?: stringResource(R.string.plants_rooms)) })
                    DropdownMenu(roomsOpen, { roomsOpen = false }) {
                        DropdownMenuItem({ Text(stringResource(R.string.plants_rooms)) }, {
                            update(query.copy(room = null))
                            roomsOpen = false
                        })
                        for (room in plants.rooms) {
                            DropdownMenuItem({ Text(room.name) }, {
                                update(query.copy(room = room.id))
                                roomsOpen = false
                            })
                        }
                    }
                }
            }
            if (expanded || query.quarantine) FilterChip(query.quarantine,
                { update(query.copy(quarantine = !query.quarantine)) }, { Text(stringResource(R.string.plants_quarantine)) })
            if (expanded || query.dormant) FilterChip(query.dormant,
                { update(query.copy(dormant = !query.dormant)) }, { Text(stringResource(R.string.plants_dormant)) })
            if (expanded || query.problem) FilterChip(query.problem,
                { update(query.copy(problem = !query.problem)) }, { Text(stringResource(R.string.plants_problem)) })
        }
    }
}

@Composable
private fun Identity(row: PlantRow, names: SubjectNames, modifier: Modifier) {
    val name = names.plant(row.plant)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(name.text, style = MaterialTheme.typography.titleMedium,
            fontStyle = if (name.italic) FontStyle.Italic else null, maxLines = 2, overflow = TextOverflow.Ellipsis)
        names.botanicalUnderNickname(row.plant)?.let { Meta(it, italic = true) }
        val location = listOfNotNull(row.number?.let { stringResource(R.string.plants_number, it.removePrefix("#")) },
            row.location).joinToString(" · ")
        if (location.isNotEmpty()) Meta(location)
        val state = listOfNotNull(
            if (row.favourite) stringResource(R.string.plants_favourite) else null,
            if (!row.active) stringResource(statusLabel(row.status)) else null,
            if (row.plant.dormantSince != null) stringResource(R.string.plants_dormant) else null,
            if (row.plant.quarantinedSince != null) stringResource(R.string.plants_quarantine) else null,
            if (row.problem) stringResource(R.string.plants_problem) else null,
        ).joinToString(" · ")
        if (state.isNotEmpty()) Text(state, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary)
    }
}

private fun statusLabel(status: PlantStatus?) = when (status) {
    PlantStatus.Died -> R.string.plants_status_died
    PlantStatus.GivenAway -> R.string.plants_status_given_away
    PlantStatus.Sold -> R.string.plants_status_sold
    PlantStatus.Active -> R.string.plants_status_potted_with_other
    null -> R.string.plants_unknown_status
}

@Composable
internal fun Meta(text: String, modifier: Modifier = Modifier, italic: Boolean = false) {
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontStyle = if (italic) FontStyle.Italic else null)
}

@Composable
internal fun Retry(message: Int, retry: () -> Unit) {
    Column(Modifier.padding(16.dp)) {
        Text(stringResource(message))
        TextButton(onClick = retry) { Text(stringResource(R.string.plants_retry)) }
    }
}
