package app.stikling.plants

import app.stikling.watering.waterPage
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import kotlin.time.Clock
import kotlinx.datetime.todayIn
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.Announced
import app.stikling.CollectionView
import app.stikling.Loading
import app.stikling.problems.BackButton
import app.stikling.PickedItem
import app.stikling.R
import app.stikling.SignedOutLeftCard
import app.stikling.StiklingApplication
import app.stikling.largeText
import app.stikling.labels.LabelSelectionBar
import app.stikling.labels.LabelSelectionHost
import app.stikling.core.model.FloweringStage
import app.stikling.growing.FloweringBadge
import app.stikling.core.model.PlantStatus
import app.stikling.core.plantform.LineageNotes
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.plants.*
import app.stikling.share.PlantListShareSheet
import app.stikling.share.plantsToShare
import app.stikling.core.wishes.WishSearch
import app.stikling.rooms.roomRoundStarter
import app.stikling.watering.LocalCardRound
import app.stikling.round.RoomRoundOrigin
import app.stikling.today.SubjectNames
import app.stikling.wishes.wishFallbacks
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json

private val querySaver = Saver<PlantQuery, String>(
    save = { Json.encodeToString(it) }, restore = { Json.decodeFromString(it) },
)

@Composable
internal fun PlantsScreen(
    app: StiklingApplication,
    view: CollectionView,
    addPlant: Boolean = false,
    onAdded: () -> Unit = {},
    /** A room opens a fresh Plants page on the calling stack, not over the filters the Plants tab remembers. */
    initialPlace: String? = null,
    backToPlace: (() -> Unit)? = null,
    initialCode: String? = null,
    /** null: all genera; empty: the plants with no genus, as on the collection bar. */
    initialGenus: String? = null,
    collectionBack: Boolean = false,
    load: suspend (StiklingApplication, CollectionView, String, Boolean) -> ListSnapshot = ::loadList,
) {
    val initial = InitialGoodMonth.current
    var linkedCode by rememberSaveable(view.space.id, initialCode) { mutableStateOf(initialCode) }
    var query by rememberSaveable(view.space.id, initialPlace, initialCode, initialGenus, stateSaver = querySaver) {
        mutableStateOf(if (initialCode != null) PlantQuery(status = PlantGroup.All)
            else PlantQuery(goodFor = initial.takeIf { initialPlace == null && !collectionBack },
                genus = initialGenus?.ifEmpty { null }, noGenus = initialGenus == ""))
    }
    // A view the user opens, or a different room or spot they choose, replaces the link's explicit filter.
    var linkedPlace by rememberSaveable(view.space.id, initialPlace) { mutableStateOf(initialPlace) }
    fun changeFilters(next: PlantQuery) {
        if (next.room != query.room || next.spot != query.spot) linkedPlace = null
        query = next
    }
    var display by rememberDisplay(app, view.space.id)
    val grid = display.layout == PlantLayout.Grid
    val table = display.layout == PlantLayout.Table
    val logs = table || display.sort == PlantSort.LastActivity
    val horizontal = rememberScrollState()
    var viewsOpen by rememberSaveable(view.space.id) { mutableStateOf(false) }
    var columnsOpen by rememberSaveable(view.space.id) { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    // A plant, and the rooms, propagations and plants its page led to
    var pages by rememberSaveable(view.space.id) { mutableStateOf(emptyList<String>()) }
    val scroll = rememberLazyGridState()
    val language = stringResource(R.string.today_language)
    val names = remember(language) { SubjectNames(app.resources) }
    val sync = app.sync.state.collectAsStateWithLifecycle()
    val signedOutLeft by remember { derivedStateOf { sync.value.signedOutLeft } }
    val canEdit by remember(view.space) { derivedStateOf { sync.value.active?.let { it.space == view.space && it.canEdit } == true } }
    var attempt by remember { mutableIntStateOf(0) }

    // Today can ask for the form once. It is opened here and the request is dropped at once,
    // so a closed form stays closed through a rotation and a later visit to the tab.
    LaunchedEffect(addPlant) {
        if (addPlant) {
            if (canEdit) pages = listOf(newPlantPage())
            onAdded()
        }
    }

    // A changed space discards the old load and its images; a revision reloads in place without flashing Loading.
    key(view.space, language) {
        var snapshot by remember { mutableStateOf<ListSnapshot?>(null) }
        var failed by remember { mutableStateOf(false) }
        // Picked for labels. The key above drops them with the collection, and they survive a turn of the phone
        var selecting by rememberSaveable { mutableStateOf(false) }
        val picks = rememberSaveable(view.space.id, saver = plantPicksSaver) { PlantPicks() }
        var picked by picks.plants
        var potsWhenPicked by picks.pots
        var pickLost by picks.lost
        var batch by picks.batch
        var cold by rememberSaveable { mutableStateOf(false) }
        var updated by remember { mutableStateOf<BatchResult?>(null) }
        val canLog = sync.value.active?.let { it.space == view.space && it.canLog } == true
        // An old list must not start its round in another collection or for a role that has left
        val startRound = roomRoundStarter(view.space, sync.value.active, LocalCardRound.current, origin = RoomRoundOrigin.Plants) {
            app.sync.state.value.active
        }
        // Keep the scope of a selected share even if sync removes the last picked plant.
        var shareSelection by picks.share
        val shareOpen = shareSelection != null
        var everyday by remember { mutableStateOf<EverydayNameBook?>(null) }
        LaunchedEffect(language, shareOpen) {
            if (shareOpen && everyday == null) {
                try {
                    everyday = app.names.everyday(language)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The botanical names alone still make a usable list.
                }
            }
        }
        LaunchedEffect(canEdit) {
            if (!canEdit && sync.value.active?.space == view.space) {
                selecting = false
                picked = emptyMap()
                potsWhenPicked = emptyMap()
                picks.labels.value = null
                pickLost = false
            }
        }
        LaunchedEffect(view.revision, logs, attempt, linkedCode) {
            try {
                val wanted = linkedCode
                val loaded = withContext(Dispatchers.Default) {
                    val snapshot = load(app, view, language, logs)
                    if (wanted == null) snapshot else snapshot.copy(collectorCode = wanted, collectorIds =
                        LineageNotes.read(app.records.open(), view.space, language).sharing(wanted))
                }
                query = loaded.plants.available(query, linkedPlace)
                snapshot = loaded
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
        val loaded = snapshot
        val list = loaded?.plants
        fun retryLoad() { attempt++ }
        when {
            // The list stays read behind an open page, so it is there on the way back
            pages.isNotEmpty() -> Unit
            picks.labels.value != null -> LabelSelectionHost(view, null, null, fromPlants = picks.labels) { picks.labels.value = null }
            failed -> if (list == null || batch.versions.isEmpty()) Retry(R.string.plants_failed, ::retryLoad)
            loaded == null || list == null || linkedCode != null && loaded.collectorCode != linkedCode -> Loading(Modifier.padding(32.dp))
            else -> {
                LaunchedEffect(list) {
                    // Never silently apply a change to only the survivors of a selection.
                    val live = list.rows.mapTo(mutableSetOf()) { it.plant.id }
                    if (picked.keys.any { it !in live }) {
                        picked = emptyMap()
                        potsWhenPicked = emptyMap()
                        pickLost = true
                    }
                    if (list.rows.isEmpty()) selecting = false
                }
                val today = Clock.System.todayIn(TimeZone.currentSystemDefault())
                val month = today.month.ordinal + 1
                val words = listWords()
                val settings = remember(list, display) { display.table(list) }
                val cells = remember(loaded, settings, words, today) {
                    TableCells(loaded.order, words, DiaryText(app.resources, language), today, list, settings)
                }
                val visible = remember(loaded, query, month, display, linkedCode) {
                    val rows = list.filter(query, month, loaded.order)
                    val filtered = if (linkedCode == null) rows else rows.filter { it.plant.id in loaded.collectorIds }
                    if (table) loaded.order.table(filtered, settings, cells::show)
                    else loaded.order.sorted(filtered, display.sort, query)
                }
                val cleared = remember(query, linkedCode) { query.clearFiltersTarget(hasCollectorCode = linkedCode != null) }
                val clearFilters: (() -> Unit)? = cleared?.let { target ->
                    {
                        linkedCode = null
                        changeFilters(target)
                    }
                }
                val sections = remember(visible, display.sort, display.layout, language) {
                    plantListSections(visible, display.sort, display.layout, language)
                }
                val elsewhere = remember(list, query.tags) { list.taggedElsewhere(query.tags) }
                val fallbacks = remember(app.resources) { wishFallbacks(app.resources) }
                val wishMatches = remember(loaded, query.search, loaded.wishNames, fallbacks, language) {
                    WishSearch.openWishes(loaded.wishes, query.search, loaded.wishNames, fallbacks, language)
                }
                val hasSavedAwayView = remember(list, loaded.views) {
                    list.rows.isEmpty() && loaded.views.views.any { list.taggedElsewhere(it.filters.tags).isNotEmpty() }
                }
                fun addPicks(rows: List<PlantRow>) {
                    val added = rows.filter { it.plant.id !in picked }
                    if (added.isNotEmpty()) {
                        val ids = added.mapTo(mutableSetOf()) { it.plant.id }
                        potsWhenPicked = potsWhenPicked + list.companionsWhenPicked(ids)
                        picked = picked + added.associate { it.plant.id to it.listVersion }
                        pickLost = false
                    }
                }
                fun applyView(saved: SavedPlantView) {
                    linkedCode = null
                    linkedPlace = null
                    query = list.available(saved.filters)
                    display = saved.apply(display)
                    viewsOpen = false
                    expanded = false
                }
                if (cold) ColdNightSheet(list, names, loaded.units, canEdit, { cold = false },
                    { cold = false; pages = listOf("plant:$it") }, { cold = false; batch = it })
                if (viewsOpen) ViewsDialog(app, view, loaded.views, query, display.with(settings), canEdit,
                    { viewsOpen = false }, ::applyView)
                if (table && columnsOpen) ColumnDialog(cells, { columnsOpen = false }) { display = display.with(it) }
                // Wider tiles for larger text, so a name in the grid has room
                val tile = 144.dp * LocalDensity.current.fontScale.coerceIn(1f, 2f)
                Column(Modifier.widthIn(max = 1240.dp).fillMaxSize().imePadding()) {
                    if (sections.showLetters) PlantListJump(sections, scroll)
                    LazyVerticalGrid(
                        columns = if (table) GridCells.Fixed(1) else GridCells.Adaptive(if (grid) tile else 320.dp),
                        state = scroll,
                        contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    ) {
                        if (backToPlace != null) item(span = { GridItemSpan(maxLineSpan) }) {
                            val place = list.places.nameOf(initialPlace)
                            Box {
                                BackButton(
                                    if (collectionBack) stringResource(R.string.back)
                                    else if (place != null) stringResource(R.string.round_back_to, place) else stringResource(R.string.back),
                                    backToPlace,
                                )
                            }
                        }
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
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                                    if (list.rows.isNotEmpty())
                                        PlantListDestinations(canLog, open = { pages = listOf(it) }, coldNight = { cold = true }, canEdit = canEdit,
                                            select = if (selecting) null else ({ selecting = true }))
                                    if (!selecting) TextButton(onClick = { pages = listOf("collection:") },
                                        modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.collection_open))
                                    }
                                    if (canEdit && !selecting) TextButton(
                                        onClick = { pages = listOf("stocktake") },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) { Text(stringResource(R.string.today_stocktake)) }
                                    if (canEdit && !selecting) TextButton(onClick = { pages = listOf("quick-add:") },
                                        modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.quick_title))
                                    }
                                    if (canEdit && !selecting) TextButton(onClick = { pages = listOf("plant-import:") },
                                        modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.r7_transfer_account_importtitle))
                                    }
                                    // A new plant that starts with its photos, as the web's link from the first screen
                                    if (canEdit && !selecting) TextButton(onClick = { pages = listOf(newPhotosPlantPage()) },
                                        modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.plant_from_photos_link))
                                    }
                                    if (!selecting && list.rows.any { it.active && it.plant.lowestTemperature != null })
                                        TextButton({ cold = true }) { Text(stringResource(R.string.list_cold)) }
                                    // Picking rows for labels is for someone who can change plants, as on the web
                                    if (canEdit && list.rows.isNotEmpty()) TextButton(onClick = {
                                        selecting = !selecting
                                        if (!selecting) {
                                            picked = emptyMap()
                                            potsWhenPicked = emptyMap()
                                            pickLost = false
                                        }
                                    }, Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(if (selecting) R.string.label_selection_done else R.string.label_selection_select))
                                    }
                                    if (list.rows.isNotEmpty()) {
                                        TextButton(onClick = { display = display.copy(layout = if (grid || table) PlantLayout.List else PlantLayout.Grid) }) {
                                            Text(stringResource(if (grid || table) R.string.plants_list else R.string.plants_grid))
                                        }
                                        if (table) TextButton({ columnsOpen = true }) { Text(stringResource(R.string.list_columns)) }
                                        else TextButton({ display = display.copy(layout = PlantLayout.Table) }) { Text(stringResource(R.string.list_viewtable)) }
                                    }
                                    if (linkedCode == null && list.rows.isNotEmpty()) TextButton(onClick = { shareSelection = if (selecting) picked.keys.toList() else emptyList() },
                                        enabled = visible.isNotEmpty() || picked.isNotEmpty(),
                                        modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.plant_list_share_as_text))
                                    }
                                    if (!selecting && sync.value.active?.let { it.space == view.space && it.canLog } == true)
                                        TextButton(onClick = { pages = listOf(waterPage()) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                            Text(stringResource(R.string.wp_water_title))
                                        }
                                    // Everyone can see all the photos, as on the web
                                    if (!selecting) TextButton(onClick = { pages = listOf(allPhotosPage()) },
                                        modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.all_photos_title))
                                    }
                                    // The one button here with an empty collection too, since a name is all it takes
                                    if (canEdit && !selecting) Button({ pages = listOf(newPlantPage()) }, Modifier.heightIn(min = 48.dp), shape = ControlShape,
                                        contentPadding = PaddingValues(start = 12.dp, end = 16.dp)) {
                                        Icon(painterResource(R.drawable.ic_plus), null, Modifier.size(20.dp))
                                        Text(stringResource(R.string.plant_form_add), Modifier.padding(start = 6.dp))
                                    }
                                }
                            }
                        }
                        if (signedOutLeft) item(span = { GridItemSpan(maxLineSpan) }) { SignedOutLeftCard() }
                        if (list.rows.isEmpty() && query.tags.isEmpty() && !hasSavedAwayView) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                EmptyPlantCollection(sync.value, view.space, open = { pages = listOf(it) })
                            }
                        } else {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Column {
                                    Filters(list, query, month, expanded, { expanded = !expanded }, ::changeFilters)
                                    linkedCode?.let { code -> CollectorCodeChip(code) { linkedCode = null } }
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (visible.isNotEmpty() && clearFilters != null) ClearPlantFilters(clearFilters)
                                        if (!table && (expanded || display.sort != PlantSort.Name)) {
                                            val labels = listOf(R.string.list_sortname, R.string.list_sortnewest,
                                                R.string.list_sortroom, R.string.list_sortgenus, R.string.list_sortactivity)
                                            FilterChoices(stringResource(R.string.list_sortlabel), PlantSort.entries,
                                                listOf(display.sort), { words.text(labels[it.ordinal]) }) { display = display.copy(sort = it) }
                                        }
                                        if (loaded.views.views.isNotEmpty() || canEdit && (expanded || table || query != PlantQuery()))
                                            TextButton({ viewsOpen = true }) {
                                                Text(stringResource(if (loaded.views.views.isEmpty()) R.string.list_savethisview else R.string.list_views))
                                            }
                                        for (saved in loaded.views.views) Choice(linkedCode == null && saved.matches(query, display),
                                            { applyView(saved) }, saved.name)
                                    }
                                }
                            }
                            // What else there is about the picked place, as on the web
                            val place = list.places.find(query.spot ?: query.room)
                            if (place != null && !selecting) item(span = { GridItemSpan(maxLineSpan) }) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { pages = listOf("room:${place.id}") }) {
                                        Text(stringResource(R.string.plants_about_room, list.places.nameOf(place.id) ?: place.name))
                                    }
                                    TextButton(onClick = { pages = listOf("shelf:${place.id}") }) {
                                        Text(stringResource(R.string.shelf_photos_list_title))
                                    }
                                    // A room with spots of its own walks it one spot at a time, as on the web
                                    if (canLog && startRound != null && (place.roomId != null || list.places.spotsIn(place.id).isEmpty()))
                                        TextButton(onClick = { startRound(place.id) },
                                        Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.list_go_round))
                                    }
                                }
                            }
                            if (elsewhere.isNotEmpty()) item(key = "elsewhere-heading", span = { GridItemSpan(maxLineSpan) }) {
                                Meta(stringResource(R.string.r15_plants_tagged_elsewhere), Modifier.semantics { heading() })
                            }
                            // Names open profiles, also while selecting. They never enter visible, picks or quick care.
                            items(elsewhere, key = { "elsewhere:${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { link ->
                                Box {
                                    TextButton({ pages = listOf("plant:${link.id}") }, Modifier.heightIn(min = 48.dp)) {
                                        Text(link.name)
                                    }
                                }
                            }
                            if (visible.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                                if (list.rows.isEmpty() && clearFilters == null) EmptyPlantCollection(sync.value, view.space, open = { pages = listOf(it) })
                                else EmptyPlantResults(query, clearFilters)
                            }
                            if (table && visible.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                                TableLine(cells, horizontal, checked = false.takeIf { selecting }) {
                                    display = display.with(settings.tap(it))
                                }
                            }
                            items(sections.lines, key = { it.key }, span = { line ->
                                GridItemSpan(if (line is PlantListLine.Heading) maxLineSpan else 1)
                            }) { line ->
                                if (line is PlantListLine.Heading) {
                                    PlantSectionHeading(line, display.sort)
                                    return@items
                                }
                                val row = (line as PlantListLine.Entry).row
                                val id = row.plant.id
                                val name = names.plant(row.plant)
                                val checked = id in picked
                                // The web's list and grid expose quick actions, not its table or checkboxes.
                                val quickLabel = if (!selecting && !table && canLog) stringResource(R.string.list_quick, name.text) else null
                                val openQuick: (() -> Unit)? = quickLabel?.let {
                                    { batch = PlantSelection(mapOf(id to row.listVersion), quick = true) }
                                }
                                val quick: @Composable () -> Unit = {
                                    if (openQuick != null) IconButton(openQuick) {
                                        Icon(painterResource(R.drawable.ic_more), quickLabel)
                                    }
                                }
                                val body: @Composable () -> Unit = {
                                    if (table) TableLine(cells, horizontal, row, checked.takeIf { selecting })
                                    else if (grid) {
                                        Column {
                                            Box(Modifier.fillMaxWidth()) {
                                                LocalPhoto(app.media, view.space, row.cover, name.text,
                                                    Modifier.fillMaxWidth().aspectRatio(1f), inRow = true)
                                                if (selecting) Checkbox(checked, null, Modifier.align(Alignment.TopEnd))
                                            }
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Identity(row, names, Modifier.weight(1f).padding(12.dp), list.floweringBadge(row))
                                                quick()
                                            }
                                        }
                                    } else {
                                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            if (selecting) Checkbox(checked, null)
                                            LocalPhoto(app.media, view.space, row.cover, name.text, Modifier.size(64.dp),
                                                inRow = true)
                                            Identity(row, names, Modifier.weight(1f), list.floweringBadge(row), showDeathDetails = true)
                                            quick()
                                        }
                                    }
                                }
                                if (selecting) {
                                    // While picking, a row is ticked instead of opened
                                    Surface(
                                        modifier = Modifier.fillMaxWidth().toggleable(
                                            value = checked, role = Role.Checkbox,
                                            onValueChange = {
                                                if (it) addPicks(listOf(row)) else {
                                                    picked = picked - id
                                                    potsWhenPicked = potsWhenPicked - id
                                                }
                                            },
                                        ),
                                        shape = MaterialTheme.shapes.medium,
                                        color = if (checked) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surface,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    ) { body() }
                                } else PlantRowSurface(
                                    openPlant = { pages = listOf("plant:$id") }, quickLabel = quickLabel,
                                    openQuick = openQuick, content = body,
                                )
                            }
                            if (wishMatches.isNotEmpty()) item(key = "wishlist-heading", span = { GridItemSpan(maxLineSpan) }) {
                                Meta(stringResource(R.string.list_on_wishlist), Modifier.semantics { heading() })
                            }
                            // As on the wishlist, only someone who can edit opens a wish's form. Others see it there, with the same search
                            items(wishMatches, key = { "wish:${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { wish ->
                                Box {
                                    TextButton({ pages = listOf(if (canEdit) "wish-edit:${wish.id}|${Uuid.random()}" else "wishlist:${query.search?.trim().orEmpty()}") },
                                        Modifier.heightIn(min = 48.dp)) {
                                        Text(wish.name, fontStyle = if (wish.botanical) FontStyle.Italic else null)
                                    }
                                }
                            }
                        }
                    }
                    updated?.let { result ->
                        LaunchedEffect(result) { kotlinx.coroutines.delay(3500); updated = null }
                        Announced { Text(batchResultText(result), Modifier.padding(16.dp)) }
                    }
                    if (pickLost) Announced { Text(stringResource(R.string.list_selection_lost)) }
                    if (selecting && picked.isNotEmpty()) Button({
                        val companions = picked.keys.flatMap { potsWhenPicked[it].orEmpty().entries }
                            .filter { it.key !in picked }.associate { it.key to it.value }
                        batch = PlantSelection(picked, companions = companions)
                    },
                        Modifier.padding(horizontal = 16.dp)) { Text(stringResource(R.string.list_actions, picked.size)) }
                    if (selecting) LabelSelectionBar(
                        count = picked.size,
                        selectAllShown = { addPicks(visible) },
                        clear = { picked = emptyMap(); potsWhenPicked = emptyMap(); pickLost = false },
                        labels = {
                            // Every picked plant in the order of the list, as the web app sends them
                            picks.labels.value = list.rows.filter { it.plant.id in picked }.map { it.plant.id }
                        },
                    )
                }
                shareSelection?.let { selection ->
                    PlantListShareSheet(
                        plants = remember(list, visible, selection) { plantsToShare(list.rows, visible, selection) },
                        selected = selection.isNotEmpty(),
                        everyday = everyday,
                        language = language,
                        onDismiss = { shareSelection = null },
                    )
                }
            }
        }
        // A failed refresh must leave the open draft and its original selection mounted.
        if (list != null && batch.versions.isNotEmpty()) key(batch) {
            PlantBatchSheet(app, view, list, batch, { batch = PlantSelection(emptyMap()) },
                openPlant = { pages = listOf("plant:$it") }, retryLoad = if (failed) ::retryLoad else null) { result ->
                if (!batch.quick) {
                    picked = emptyMap()
                    potsWhenPicked = emptyMap()
                    pickLost = false
                    selecting = false
                }
                updated = result.copy(writes = emptyList(), cameInside = emptyMap())
                batch = PlantSelection(result.cameInside, inside = true)
            }
        }
    }

    OpenPages(app, view, pages, R.string.plants_back, quickAdded = {
        linkedCode = null
        changeFilters(PlantQuery())
        pages = emptyList()
    }) { pages = it }
}

/** The plants with one tag, gone ones too, which is where a tag in the search leads. */
@Composable
internal fun TaggedPlants(
    app: StiklingApplication, view: CollectionView, tag: String, backLabel: Int, back: () -> Unit, open: (String) -> Unit,
) = SomePlants(app, view, { Text(tag, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge) }, backLabel, back, open) {
    loadTagged(tag, it)
}

/** A list of the plants [load] finds, for the app's language. */
@Composable
internal fun SomePlants(
    app: StiklingApplication, view: CollectionView, title: @Composable (List<PlantRow>) -> Unit, backLabel: Int, back: () -> Unit,
    open: (String) -> Unit, load: suspend PlantReader.(language: String) -> List<PlantRow>,
) {
    val language = stringResource(R.string.today_language)
    val names = remember(language) { SubjectNames(app.resources) }
    val scroll = rememberLazyListState()
    var attempt by remember { mutableIntStateOf(0) }
    key(view.space, language, attempt) {
        var rows by remember { mutableStateOf<List<PlantRow>?>(null) }
        var failed by remember { mutableStateOf(false) }
        LaunchedEffect(view.revision) {
            try {
                val reader = PlantReader(app.records.open(), view.space, TimeZone.currentSystemDefault())
                rows = withContext(Dispatchers.Default) {
                    // The reader has a load of its own
                    load(reader, language)
                }
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
        val list = rows
        when {
            failed -> Retry(R.string.plants_failed) { attempt++ }
            list == null -> Loading(Modifier.padding(32.dp))
            else -> LazyColumn(
                Modifier.widthIn(max = 720.dp).fillMaxSize(), state = scroll,
                contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Column {
                        TextButton(back, Modifier.heightIn(min = 48.dp)) { Text(stringResource(backLabel)) }
                        title(list)
                        // The last plant can leave the list while the page is open
                        if (list.isEmpty()) Announced { Text(stringResource(R.string.plants_no_match)) }
                        else Meta(pluralStringResource(R.plurals.today_plants, list.size, list.size.toString()))
                    }
                }
                items(list, key = { it.plant.id }) { row ->
                    Surface(
                        onClick = { open(row.plant.id) }, Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            LocalPhoto(app.media, view.space, row.cover, names.plant(row.plant).text, Modifier.size(64.dp),
                                inRow = true)
                            Identity(row, names, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Filters(
    plants: PlantList, query: PlantQuery, month: Int, expanded: Boolean, toggle: () -> Unit, update: (PlantQuery) -> Unit,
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
                Choice(query.status == group, { update(query.copy(status = group)) },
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
                    val picked = plants.places.nameOf(query.room)
                    Choice(query.room != null, { roomsOpen = true }, picked
                        ?: stringResource(if (query.room == null) R.string.plants_rooms else R.string.rooms_gone))
                    DropdownMenu(roomsOpen, { roomsOpen = false }) {
                        PickedItem(stringResource(R.string.plants_rooms), query.room == null) {
                            update(query.copy(room = null, spot = null))
                            roomsOpen = false
                        }
                        for (room in plants.rooms) {
                            PickedItem(room.name, plants.places.find(query.room)?.id == room.id) {
                                update(query.copy(room = room.id, spot = null))
                                roomsOpen = false
                            }
                        }
                    }
                }
            }
            MoreFilters(plants, query, month, expanded, update)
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
internal fun Choice(selected: Boolean, onClick: () -> Unit, label: String, modifier: Modifier = Modifier) {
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
internal fun Identity(row: PlantRow, names: SubjectNames, modifier: Modifier, flowering: FloweringStage? = null,
                     showDeathDetails: Boolean = false) {
    val name = names.plant(row.plant)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(name.text, style = MaterialTheme.typography.titleMedium,
            fontStyle = if (name.italic) FontStyle.Italic else null,
            maxLines = if (largeText()) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
        names.botanicalUnderNickname(row.plant)?.let { Meta(it, italic = true) }
        // PlantCard has these lines; the web grid and table do not.
        if (showDeathDetails) {
            when (row.leftBecause) {
                "LostTrack" -> Meta(stringResource(R.string.list_left_lost_track))
                "Culled" -> Meta(stringResource(R.string.list_left_culled))
                "Pests" -> Meta(stringResource(R.string.list_left_pests))
            }
            row.causeOfDeath?.let { Meta(it) }
        }
        // Only a tag's page lists such a plant
        if (row.plant.livesElsewhere) Meta(row.livesWith?.let { stringResource(R.string.plant_page_lives_with, it) }
            ?: stringResource(R.string.plant_page_not_mine))
        val location = listOfNotNull(row.number?.let { stringResource(R.string.plants_number, it.removePrefix("#")) },
            row.location).joinToString(" · ")
        if (location.isNotEmpty()) Meta(location)
        val state = listOfNotNull(
            if (row.favourite) stringResource(R.string.plants_favourite) else null,
            // Living elsewhere isn't a status, and its own line already says it
            if (!row.active && !(row.plant.livesElsewhere && row.status == PlantStatus.Active))
                stringResource(statusLabel(row.status)) else null,
            if (row.plant.dormantSince != null) stringResource(R.string.plants_dormant) else null,
            if (row.plant.quarantinedSince != null) stringResource(R.string.plants_quarantine) else null,
            if (row.problem) stringResource(R.string.plants_problem) else null,
        ).joinToString(" · ")
        flowering?.let { FloweringBadge(it) }
        if (state.isNotEmpty()) Text(state, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary)
    }
}

internal fun statusLabel(status: PlantStatus?) = when (status) {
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
        Announced { Text(stringResource(message)) }
        TextButton(onClick = retry) { Text(stringResource(R.string.plants_retry)) }
    }
}
