package app.stikling.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.media.MediaStore
import app.stikling.core.plants.PlantPicture
import app.stikling.core.plants.PlantReader
import app.stikling.core.plants.PlantRow
import app.stikling.core.propagations.Batch
import app.stikling.core.propagations.BatchHistory
import app.stikling.core.propagations.Progress
import app.stikling.core.propagations.PropagationLoader
import app.stikling.core.propagations.history
import app.stikling.core.search.SearchItem
import app.stikling.core.search.SearchKind
import app.stikling.core.search.SearchLoader
import app.stikling.core.search.TextRange
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.plants.LocalPhoto
import app.stikling.plants.PlantProfile
import app.stikling.propagations.BatchProfile
import app.stikling.propagations.LocalPhotos
import app.stikling.propagations.PropagationText
import app.stikling.rooms.RoomsAccess
import app.stikling.rooms.RoomsScreen
import app.stikling.rooms.roomsAccess
import app.stikling.today.SubjectNames
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toLocalDateTime

private const val PreviewLimit = 5
private val PageWidth = 720.dp
private val RowRadius = RoundedCornerShape(12.dp)
private val ThumbRadius = RoundedCornerShape(10.dp)
private val BadgeRadius = RoundedCornerShape(999.dp)

@Composable
internal fun SearchScreen(
    collection: CollectionView,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    SearchScreen(
        collection = collection,
        openStore = { app.records.open() },
        media = app.media,
        fetchFull = { app.sync.fetchFullPhoto(collection.space, it) },
        onClose = onClose,
        modifier = modifier,
        rooms = roomsAccess(app, collection),
    )
}

@Composable
internal fun SearchScreen(
    collection: CollectionView,
    openStore: suspend () -> RecordStore,
    media: MediaStore,
    fetchFull: suspend (String) -> Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    rooms: RoomsAccess? = null,
) {
    val language = stringResource(R.string.today_language)
    val zone = remember { TimeZone.currentSystemDefault() }

    // Switching collections discards the query, open hit, loaded index and thumbnails together.
    key(collection.space.id) {
        var query by rememberSaveable { mutableStateOf("") }
        var openTarget by rememberSaveable { mutableStateOf<String?>(null) }
        var expandedKinds by rememberSaveable { mutableStateOf(emptyList<String>()) }
        var retry by remember { mutableIntStateOf(0) }
        val scope = rememberCoroutineScope()
        val session = remember(scope) { SearchSession(scope) }
        val state by session.state.collectAsStateWithLifecycle()

        LaunchedEffect(collection, language, retry) {
            session.load(collection.space, query) {
                SearchLoader(openStore(), collection.space, zone).load(language)
            }
        }

        val target = openTarget
        if (target != null) {
            val closeHit = { openTarget = null }
            BackHandler(onBack = closeHit)
            OpenedHit(
                target = target,
                collection = collection,
                openStore = openStore,
                media = media,
                fetchFull = fetchFull,
                language = language,
                zone = zone,
                onBack = closeHit,
                modifier = modifier,
                rooms = rooms,
            )
        } else {
            BackHandler(onBack = onClose)
            SearchBody(
                query = query,
                onQueryChange = { next ->
                    query = next
                    expandedKinds = emptyList()
                    session.search(next)
                },
                state = state,
                expandedKinds = expandedKinds,
                onToggleExpand = { kindName ->
                    expandedKinds = if (kindName in expandedKinds) expandedKinds - kindName else expandedKinds + kindName
                },
                onRetry = { retry++ },
                onOpen = { openTarget = targetFor(it) },
                onClose = onClose,
                media = media,
                space = collection.space,
                zone = zone,
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun SearchBody(
    query: String,
    onQueryChange: (String) -> Unit,
    state: SearchUiState,
    expandedKinds: List<String>,
    onToggleExpand: (String) -> Unit,
    onRetry: () -> Unit,
    onOpen: (SearchItem) -> Unit,
    onClose: () -> Unit,
    media: MediaStore,
    space: RecordSpace,
    zone: TimeZone,
    modifier: Modifier,
) {
    val locale = LocalConfiguration.current.locales[0]
    val dateFormatter = remember(locale) {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    }
    val covers = (state.load as? SearchLoadState.Ready)?.catalog?.covers.orEmpty()
    val clearAction = query.takeIf { it.isNotEmpty() }?.let {
        @Composable { ClearSearchButton { onQueryChange("") } }
    }

    Box(modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = PageWidth).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.back))
                    }
                    Text(
                        stringResource(R.string.search_title),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }
            item(key = "input") {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.search_placeholder)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    trailingIcon = clearAction,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    ),
                )
            }

            when {
                state.load is SearchLoadState.Failed -> {
                    item(key = "failed") {
                        FailedBox(onRetry)
                    }
                }
                query.isBlank() -> {
                    item(key = "hint") {
                        Text(
                            stringResource(R.string.search_hint),
                            modifier = Modifier.padding(top = 6.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                state.load is SearchLoadState.Loading -> {
                    item(key = "loading") {
                        CircularProgressIndicator(Modifier.padding(top = 16.dp))
                    }
                }
                state.results.isEmpty && !state.searching -> {
                    item(key = "empty") {
                        EmptyBox(query.trim())
                    }
                }
                else -> {
                    for ((kind, allItems) in state.results.nonEmpty) {
                        val isExpanded = kind.name in expandedKinds
                        val shown = if (isExpanded) allItems else allItems.take(PreviewLimit)
                        item(key = "heading:${kind.name}") {
                            GroupHeading(kind, allItems.size)
                        }
                        items(shown, key = { "${kind.name}:${it.id}:${it.note?.source ?: ""}" }) { item ->
                            ResultRow(
                                item = item,
                                cover = covers[item.id],
                                media = media,
                                space = space,
                                zone = zone,
                                dateFormatter = dateFormatter,
                                onClick = { onOpen(item) },
                            )
                        }
                        if (allItems.size > PreviewLimit) {
                            item(key = "more:${kind.name}") {
                                TextButton(
                                    onClick = { onToggleExpand(kind.name) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(
                                        if (isExpanded) stringResource(R.string.search_show_fewer)
                                        else stringResource(R.string.search_show_all, allItems.size),
                                    )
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
private fun ClearSearchButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Icon(
            painterResource(R.drawable.ic_close),
            contentDescription = stringResource(R.string.search_clear),
        )
    }
}

private fun targetFor(item: SearchItem): String? = when (item.kind) {
    SearchKind.Plant -> "plant:${item.id}"
    SearchKind.Propagation -> "propagation:${item.id}"
    SearchKind.Place -> "place:${item.id}"
    SearchKind.Note -> {
        val note = item.note
        when (note?.ownerType) {
            SubjectType.Plant -> "plant:${note.ownerId}"
            SubjectType.Propagation -> "propagation:${note.ownerId}"
            else -> null
        }
    }
}

@Composable
private fun OpenedHit(
    target: String,
    collection: CollectionView,
    openStore: suspend () -> RecordStore,
    media: MediaStore,
    fetchFull: suspend (String) -> Boolean,
    language: String,
    zone: TimeZone,
    onBack: () -> Unit,
    modifier: Modifier,
    rooms: RoomsAccess?,
) {
    val kind = target.substringBefore(':')
    val id = target.substringAfter(':')
    when (kind) {
        "place" -> RoomsScreen(
            collection = collection,
            openStore = openStore,
            language = language,
            onBack = onBack,
            modifier = modifier,
            initialPlaceId = id,
            access = rooms,
        )
        "plant" -> OpenedPlant(id, collection, openStore, media, fetchFull, language, zone, onBack, modifier)
        "propagation" -> OpenedPropagation(id, collection, openStore, media, fetchFull, language, zone, onBack, modifier)
        else -> onBack()
    }
}

private sealed interface PlantLoad {
    data object Loading : PlantLoad
    data object Failed : PlantLoad
    data class Ready(val reader: PlantReader, val row: PlantRow?) : PlantLoad
}

@Composable
private fun OpenedPlant(
    id: String,
    collection: CollectionView,
    openStore: suspend () -> RecordStore,
    media: MediaStore,
    fetchFull: suspend (String) -> Boolean,
    language: String,
    zone: TimeZone,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    val resources = LocalResources.current
    val names = remember(resources, language) { SubjectNames(resources) }
    var attempt by remember { mutableIntStateOf(0) }
    // Kept while the collection is read again after a change, so the page stays where it was
    var state by remember(id, collection.space, attempt) { mutableStateOf<PlantLoad>(PlantLoad.Loading) }
    LaunchedEffect(id, collection, language, attempt) {
        state = try {
            val reader = PlantReader(openStore(), collection.space, zone)
            val row = withContext(Dispatchers.Default) { reader.loadOne(id) }
            PlantLoad.Ready(reader, row)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PlantLoad.Failed
        }
    }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        when (val current = state) {
            PlantLoad.Loading -> CircularProgressIndicator(Modifier.padding(32.dp))
            PlantLoad.Failed -> Column(Modifier.widthIn(max = PageWidth).fillMaxWidth().padding(16.dp)) {
                TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.search_back))
                }
                FailedBox { attempt++ }
            }
            is PlantLoad.Ready -> if (current.row == null) {
                Column(Modifier.widthIn(max = PageWidth).fillMaxWidth().padding(16.dp)) {
                    TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.search_back))
                    }
                    Text(stringResource(R.string.search_missing_plant))
                }
            } else {
                PlantProfile(
                    row = current.row,
                    names = names,
                    reader = current.reader,
                    media = media,
                    space = collection.space,
                    fetchFull = fetchFull,
                    close = onBack,
                    backLabel = R.string.search_back,
                )
            }
        }
    }
}

private sealed interface PropagationLoad {
    data object Loading : PropagationLoad
    data object Failed : PropagationLoad
    data class Ready(val batch: Batch?, val history: BatchHistory?) : PropagationLoad
}

@Composable
private fun OpenedPropagation(
    id: String,
    collection: CollectionView,
    openStore: suspend () -> RecordStore,
    media: MediaStore,
    fetchFull: suspend (String) -> Boolean,
    language: String,
    zone: TimeZone,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    val resources = LocalResources.current
    val text = remember(resources, language) { PropagationText(resources) }
    val photos = remember(media, collection.space, zone, fetchFull) {
        LocalPhotos(media, collection.space, zone, fetchFull)
    }
    var attempt by remember { mutableIntStateOf(0) }
    // Kept while the collection is read again after a change, so the page stays where it was
    var state by remember(id, collection.space, attempt) { mutableStateOf<PropagationLoad>(PropagationLoad.Loading) }
    LaunchedEffect(id, collection, language, attempt) {
        state = try {
            val today = Clock.System.now().toLocalDateTime(zone).date
            val loaded = withContext(Dispatchers.Default) {
                val loader = PropagationLoader(openStore(), collection.space, zone)
                val batch = loader.load(today, language).filter(Progress.All).firstOrNull { it.id == id }
                val history = batch?.let { loader.history(it) }
                batch to history
            }
            PropagationLoad.Ready(loaded.first, loaded.second)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PropagationLoad.Failed
        }
    }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = PageWidth).fillMaxSize()) {
            TextButton(onClick = onBack, modifier = Modifier.padding(horizontal = 8.dp).heightIn(min = 48.dp)) {
                Text(stringResource(R.string.search_back))
            }
            when (val current = state) {
                PropagationLoad.Loading -> CircularProgressIndicator(Modifier.padding(24.dp))
                PropagationLoad.Failed -> Box(Modifier.padding(16.dp)) { FailedBox { attempt++ } }
                is PropagationLoad.Ready -> if (current.batch == null || current.history == null) {
                    Text(stringResource(R.string.search_missing_propagation), Modifier.padding(16.dp))
                } else {
                    BatchProfile(current.batch, current.history, text, photos)
                }
            }
        }
    }
}

@Composable
private fun GroupHeading(kind: SearchKind, count: Int) {
    val label = stringResource(
        when (kind) {
            SearchKind.Place -> R.string.search_group_places
            SearchKind.Plant -> R.string.search_group_plants
            SearchKind.Propagation -> R.string.search_group_propagations
            SearchKind.Note -> R.string.search_group_notes
        },
    )
    val locale = LocalConfiguration.current.locales[0]
    Text(
        text = stringResource(R.string.search_group_heading, label.uppercase(locale), count),
        modifier = Modifier.padding(top = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.bodySmall.copy(
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.03.sp,
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ResultRow(
    item: SearchItem,
    cover: PlantPicture?,
    media: MediaStore,
    space: RecordSpace,
    zone: TimeZone,
    dateFormatter: DateTimeFormatter,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth()
            .clip(RowRadius)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, RowRadius)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .heightIn(min = 48.dp)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (item.kind) {
            SearchKind.Plant -> {
                PlantOrPropThumb(cover, media, space, item.title, isPlant = true)
                SubjectText(item, badgeRes = R.string.search_badge_gone, badgeTinted = false, Modifier.weight(1f))
            }
            SearchKind.Propagation -> {
                PlantOrPropThumb(cover, media, space, item.title, isPlant = false)
                SubjectText(item, badgeRes = R.string.search_badge_done, badgeTinted = true, Modifier.weight(1f))
            }
            SearchKind.Place -> {
                Box(
                    Modifier.size(44.dp).clip(ThumbRadius).background(colors.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_room),
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                        tint = colors.primary,
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        item.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    item.meta?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            SearchKind.Note -> {
                val note = item.note!!
                val day = note.date.toLocalDateTime(zone).date.toJavaLocalDate().format(dateFormatter)
                val metaLine = listOfNotNull(day, note.ownerName, note.label, item.meta).joinToString(" · ")
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        metaLine,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        markedSnippet(note.snippet, note.ranges),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlantOrPropThumb(
    cover: PlantPicture?,
    media: MediaStore,
    space: RecordSpace,
    name: String,
    isPlant: Boolean,
) {
    if (cover != null) {
        LocalPhoto(media, space, cover, name, Modifier.size(48.dp))
    } else {
        val colors = MaterialTheme.colorScheme
        val container = if (isPlant) colors.tertiaryContainer else colors.primaryContainer
        val tint = if (isPlant) colors.tertiary else colors.primary
        val icon = if (isPlant) R.drawable.ic_plants else R.drawable.ic_propagate
        Box(
            Modifier.size(48.dp).clip(ThumbRadius).background(container),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp), tint = tint)
        }
    }
}

@Composable
private fun SubjectText(
    item: SearchItem,
    badgeRes: Int,
    badgeTinted: Boolean,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                item.title,
                style = if (item.italicTitle) {
                    MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontStyle = FontStyle.Italic,
                        fontSize = 16.sp,
                    )
                } else {
                    MaterialTheme.typography.titleMedium
                },
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.gone) {
                val bg = if (badgeTinted) colors.primaryContainer else colors.background
                val fg = if (badgeTinted) colors.onPrimaryContainer else colors.onSurfaceVariant
                Text(
                    stringResource(badgeRes),
                    modifier = Modifier.clip(BadgeRadius)
                        .background(bg)
                        .border(1.dp, colors.outlineVariant, BadgeRadius)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                    color = fg,
                )
            }
        }
        item.subtitle?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        item.meta?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun markedSnippet(text: String, ranges: List<TextRange>): AnnotatedString = buildAnnotatedString {
    append(text)
    for (range in ranges) {
        val end = (range.start + range.length).coerceAtMost(text.length)
        if (range.start in 0..<end) {
            addStyle(SpanStyle(fontWeight = FontWeight.Bold), range.start, end)
        }
    }
}

@Composable
private fun EmptyBox(query: String) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth()
            .padding(top = 8.dp)
            .clip(RowRadius)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, RowRadius)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            stringResource(R.string.search_nothing, query),
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
        )
        Text(
            stringResource(R.string.search_nothing_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun FailedBox(onRetry: () -> Unit) {
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.search_failed),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.error,
        )
        OutlinedButton(
            onClick = onRetry,
            modifier = Modifier.heightIn(min = 48.dp),
            shape = ThumbRadius,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
        ) {
            Text(stringResource(R.string.search_retry))
        }
    }
}
