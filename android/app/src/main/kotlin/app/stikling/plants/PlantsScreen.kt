package app.stikling.plants

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.stikling.Announced
import app.stikling.CollectionView
import app.stikling.FirstRunCard
import app.stikling.Loading
import app.stikling.PickedItem
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.largeText
import app.stikling.core.model.PlantStatus
import app.stikling.core.plants.*
import app.stikling.today.SubjectNames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json

private val querySaver = Saver<PlantQuery, String>(
    save = { Json.encodeToString(it) }, restore = { Json.decodeFromString(it) },
)

@Composable
internal fun PlantsScreen(app: StiklingApplication, view: CollectionView) {
    var query by rememberSaveable(stateSaver = querySaver) { mutableStateOf(PlantQuery()) }
    var grid by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val scroll = rememberLazyGridState()
    val language = stringResource(R.string.today_language)
    val names = remember(language) { SubjectNames(app.resources) }
    val close = { selected = null }
    BackHandler(enabled = selected != null, onBack = close)
    var attempt by remember { mutableIntStateOf(0) }

    // A changed space or revision discards the old load, including its images, before drawing again.
    key(view, language, attempt) {
        var reader by remember { mutableStateOf<PlantReader?>(null) }
        var plants by remember { mutableStateOf<PlantList?>(null) }
        var failed by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            try {
                val source = PlantReader(app.records.open(), view.space, TimeZone.currentSystemDefault())
                reader = source
                plants = withContext(Dispatchers.Default) { source.load(language) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
        val list = plants
        val id = selected
        when {
            failed -> Retry(R.string.plants_failed) { attempt++ }
            list == null -> Loading(Modifier.padding(32.dp))
            id != null -> {
                val row = list.rows.firstOrNull { it.plant.id == id }
                if (row == null) {
                    TextButton(onClick = close) { Text(stringResource(R.string.plants_back)) }
                    Text(stringResource(R.string.plants_missing))
                } else {
                    PlantProfile(row, names, reader!!, app.media, view.space,
                        { app.sync.fetchFullPhoto(view.space, it) }, close)
                }
            }
            else -> {
                LaunchedEffect(list) {
                    if (query.room != null && list.rooms.none { it.id == query.room }) query = query.copy(room = null)
                }
                val visible = remember(list, query) { list.filter(query) }
                // Wider tiles for larger text, so a name in the grid has room
                val tile = 144.dp * LocalDensity.current.fontScale.coerceIn(1f, 2f)
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(if (grid) tile else 320.dp),
                    state = scroll,
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.widthIn(max = 1240.dp).fillMaxSize().imePadding(),
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        // The view button drops under the title when large text leaves no room beside it.
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            itemVerticalAlignment = Alignment.CenterVertically) {
                            Column {
                                Text(stringResource(R.string.plants), Modifier.semantics { heading() },
                                    style = MaterialTheme.typography.headlineLarge)
                                // Said when a filter or a search changes it
                                if (list.rows.isNotEmpty()) Box(Modifier.semantics(mergeDescendants = true) {
                                    liveRegion = LiveRegionMode.Polite
                                }) {
                                    Meta(pluralStringResource(
                                        R.plurals.today_plants, visible.size, visible.size.toString(),
                                    ))
                                }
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
                                onClick = { selected = row.plant.id },
                                shape = MaterialTheme.shapes.medium,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            ) {
                                val name = names.plant(row.plant)
                                if (grid) {
                                    Column {
                                        LocalPhoto(app.media, view.space, row.cover, name.text,
                                            Modifier.fillMaxWidth().aspectRatio(1f), inRow = true)
                                        Identity(row, names, Modifier.padding(12.dp))
                                    }
                                } else {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        LocalPhoto(app.media, view.space, row.cover, name.text, Modifier.size(64.dp),
                                            inRow = true)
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
}

@Composable
private fun Filters(
    plants: PlantList, query: PlantQuery, expanded: Boolean, toggle: () -> Unit, update: (PlantQuery) -> Unit,
) {
    var roomsOpen by remember { mutableStateOf(false) }
    Column {
        val search: @Composable (Modifier) -> Unit = { modifier ->
            OutlinedTextField(
                query.search.orEmpty(), { update(query.copy(search = it)) },
                modifier, singleLine = true,
                label = { Text(stringResource(R.string.plants_search)) },
            )
        }
        val filters: @Composable () -> Unit = {
            FilterChip(
                selected = expanded, onClick = toggle, label = { Text(stringResource(R.string.plants_filters)) },
                // Says whether the filters are folded out, which the tint alone doesn't
                modifier = Modifier.semantics {
                    if (expanded) collapse { toggle(); true } else expand { toggle(); true }
                },
            )
        }
        if (largeText()) {
            search(Modifier.fillMaxWidth())
            filters()
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                search(Modifier.weight(1f))
                filters()
            }
        }
        FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (group in PlantGroup.entries) {
                val label = when (group) {
                    PlantGroup.Active -> R.string.plants_status_active
                    PlantGroup.Gone -> R.string.plants_gone
                    PlantGroup.All -> R.string.plants_all
                }
                Choice(query.status == group, { update(query.copy(status = group, goneAs = null)) },
                    stringResource(label), Modifier.semantics { role = Role.RadioButton })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (query.status == PlantGroup.Gone) {
                for (kind in listOf(PlantStatus.Died, PlantStatus.GivenAway, PlantStatus.Sold)) {
                    val picked = query.goneAs == kind
                    Choice(picked, { update(query.copy(goneAs = if (picked) null else kind)) },
                        stringResource(statusLabel(kind)))
                }
            }
            if ((expanded && plants.rooms.isNotEmpty()) || query.room != null) {
                Box {
                    val picked = plants.rooms.find { it.id == query.room }
                    Choice(query.room != null, { roomsOpen = true }, picked?.name ?: stringResource(R.string.plants_rooms))
                    DropdownMenu(roomsOpen, { roomsOpen = false }) {
                        PickedItem(stringResource(R.string.plants_rooms), query.room == null) {
                            update(query.copy(room = null))
                            roomsOpen = false
                        }
                        for (room in plants.rooms) {
                            PickedItem(room.name, query.room == room.id) {
                                update(query.copy(room = room.id))
                                roomsOpen = false
                            }
                        }
                    }
                }
            }
            if (expanded || query.quarantine) Choice(query.quarantine,
                { update(query.copy(quarantine = !query.quarantine)) }, stringResource(R.string.plants_quarantine))
            if (expanded || query.dormant) Choice(query.dormant,
                { update(query.copy(dormant = !query.dormant)) }, stringResource(R.string.plants_dormant))
            if (expanded || query.problem) Choice(query.problem,
                { update(query.copy(problem = !query.problem)) }, stringResource(R.string.plants_problem))
        }
    }
}

/** A filter chip with a tick when it is on, since its tint alone is hard to see. */
@Composable
private fun Choice(selected: Boolean, onClick: () -> Unit, label: String, modifier: Modifier = Modifier) {
    FilterChip(
        selected, onClick, { Text(label) }, modifier,
        leadingIcon = if (selected) {
            { Icon(painterResource(R.drawable.ic_check), contentDescription = null, Modifier.size(FilterChipDefaults.IconSize)) }
        } else {
            null
        },
    )
}

@Composable
internal fun Identity(row: PlantRow, names: SubjectNames, modifier: Modifier, profile: Boolean = false) {
    val name = names.plant(row.plant)
    val whole = profile || largeText()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(name.text, if (profile) Modifier.semantics { heading() } else Modifier,
            style = if (profile) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.titleMedium,
            fontStyle = if (name.italic) FontStyle.Italic else null,
            maxLines = if (whole) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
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
internal fun Meta(text: String, italic: Boolean = false) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontStyle = if (italic) FontStyle.Italic else null)
}

@Composable
internal fun Retry(message: Int, retry: () -> Unit) {
    Column(Modifier.padding(16.dp)) {
        Announced { Text(stringResource(message)) }
        TextButton(onClick = retry) { Text(stringResource(R.string.plants_retry)) }
    }
}
