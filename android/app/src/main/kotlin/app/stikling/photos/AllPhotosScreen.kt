package app.stikling.photos

import app.stikling.displayFormats
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.Announced
import app.stikling.CollectionView
import app.stikling.Loading
import app.stikling.OutlineButton
import app.stikling.PhotoBitmapCache
import app.stikling.PickedItem
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.plants.Retry
import app.stikling.problems.BackButton
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Title
import app.stikling.rememberKeptGridState
import app.stikling.rememberPhotoCache
import app.stikling.core.care.SubjectType
import app.stikling.core.model.Photo
import app.stikling.core.model.Plant
import app.stikling.core.model.Place
import app.stikling.core.model.Propagation
import app.stikling.core.model.RecordReader
import app.stikling.core.model.displayNameOrder
import app.stikling.core.photos.AllPhotos
import app.stikling.core.photos.AllPhotosFilter
import app.stikling.core.photos.PhotoMonth
import app.stikling.core.photos.PhotoTile
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.RecordKinds
import app.stikling.core.tags.TagPageRules
import app.stikling.core.today.Places
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject

private const val MonthsPerPage = 12

/**
 * Every photo of the collection, by month, newest first, as on the web. A tile opens the plant or
 * cutting at that photo. The picks and how many months are shown survive a turn of the phone.
 */
@Composable
internal fun AllPhotosScreen(
    collection: CollectionView,
    onBack: () -> Unit,
    openPhoto: (SubjectType, String, String) -> Unit,
) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val language = stringResource(R.string.today_language)
    val resources = LocalResources.current
    val locale = LocalConfiguration.current.locales[0]
    val zone = TimeZone.currentSystemDefault()
    var plantId by rememberSaveable(collection.space.id) { mutableStateOf<String?>(null) }
    var roomId by rememberSaveable(collection.space.id) { mutableStateOf<String?>(null) }
    var tag by rememberSaveable(collection.space.id) { mutableStateOf<String?>(null) }
    var shown by rememberSaveable(collection.space.id) { mutableIntStateOf(MonthsPerPage) }
    var attempt by remember { mutableIntStateOf(0) }
    val monthFormat = remember(locale, resources) {
        DateTimeFormatter.ofPattern(resources.getString(R.string.all_photos_format_month), locale)
    }
    val dayFormat = remember(locale, resources) {
        displayFormats.date(resources.getString(R.string.all_photos_format_day), locale)
    }

    // A changed space discards the old load and its images; a revision reloads in place without flashing Loading.
    key(collection.space, language, attempt) {
        var page by remember { mutableStateOf<AllPhotosPage?>(null) }
        var failed by remember { mutableStateOf(false) }
        val filter = AllPhotosFilter(plantId, roomId, tag)
        var snapshot by remember(collection.revision, zone) { mutableStateOf<((AllPhotosFilter) -> AllPhotosPage)?>(null) }
        LaunchedEffect(collection.revision, filter, zone) {
            try {
                val select = snapshot ?: withContext(Dispatchers.Default) {
                    readAllPhotos(app, collection.space, language, zone)
                }.also { snapshot = it }
                page = withContext(Dispatchers.Default) { select(filter) }
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
        val loaded = page
        // A picked choice that a reload has left nothing for is dropped, as on the web
        LaunchedEffect(loaded) {
            if (loaded == null) return@LaunchedEffect
            if (plantId != null && loaded.plantChoices.none { it.first == plantId }) plantId = null
            if (roomId != null && loaded.roomChoices.none { it.id == roomId }) roomId = null
            if (tag != null && loaded.tagChoices.none { TagPageRules.same(it, tag) }) tag = null
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(144.dp * LocalDensity.current.fontScale.coerceIn(1f, 2f)),
            state = rememberKeptGridState(collection.space.id, ready = loaded != null && !failed),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.widthIn(max = 1240.dp).fillMaxSize().imePadding(),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                BackButton(stringResource(R.string.plants_back), onBack)
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Title(stringResource(R.string.all_photos_title))
            }
            when {
                failed -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Retry(R.string.all_photos_read_failed) { attempt++ }
                }
                loaded == null -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Loading(Modifier.padding(32.dp))
                }
                loaded.everything.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Muted(stringResource(R.string.all_photos_empty))
                        OutlineButton(stringResource(R.string.all_photos_empty_link), onBack)
                    }
                }
                else -> {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Filters(
                            loaded, plantId, roomId, tag,
                            pickPlant = { plantId = it; shown = MonthsPerPage },
                            pickRoom = { roomId = it; shown = MonthsPerPage },
                            pickTag = { tag = it; shown = MonthsPerPage },
                        )
                    }
                    if (loaded.months.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                        Announced { Muted(stringResource(R.string.all_photos_no_match)) }
                    }
                    for (month in loaded.months.take(shown)) {
                        item(
                            key = "month:${month.year}-${month.month}",
                            span = { GridItemSpan(maxLineSpan) },
                        ) {
                            Heading(java.time.YearMonth.of(month.year, month.month).format(monthFormat))
                        }
                        items(month.photos, key = { it.photo.id }) { tile ->
                            AllPhotoTile(tile, app, collection.space, collection.revision, zone, dayFormat, openPhoto)
                        }
                    }
                    if (shown < loaded.months.size) item(span = { GridItemSpan(maxLineSpan) }) {
                        OutlineButton(stringResource(R.string.all_photos_show_earlier), { shown += MonthsPerPage })
                    }
                }
            }
        }
    }
}

/** What one read of the collection gives the page: the tiles, the months and the filter choices. */
private class AllPhotosPage(
    val everything: List<PhotoTile>,
    val months: List<PhotoMonth>,
    val plantChoices: List<Pair<String, String>>,
    val roomChoices: List<Place>,
    val tagChoices: List<String>,
)

/** Reads and works out the page off the main thread. The choices come from every photo, not the filtered ones. */
private suspend fun readAllPhotos(
    app: StiklingApplication, space: RecordSpace, language: String, zone: TimeZone,
): (AllPhotosFilter) -> AllPhotosPage {
    val store = app.records.open()
    val reader = RecordReader(zone)
    // A record that can't be read is left out, as the app's other reads leave it out
    fun <T> List<RawRecord>.read(decode: (JsonObject) -> T?): List<T> =
        mapNotNull { raw -> runCatching { decode(raw.data) }.getOrNull() }
    val places = Places(store.listReadable(space, RecordKinds.places.name)
        .read { reader.decode<Place>(it, keepMerges = true, keepDeleted = true) })
    val plants = store.listReadable(space, RecordKinds.plants.name).read { reader.decode<Plant>(it) }
    val propagations = store.listReadable(space, RecordKinds.propagations.name).read { reader.decode<Propagation>(it) }
    val photos = store.listReadable(space, RecordKinds.photos.name).read { reader.decode<Photo>(it) }
    val everything = AllPhotos.tiles(photos, plants, propagations, places, language = language)
    val order = displayNameOrder(language)
    val plantChoices = everything.filter { it.kind == SubjectType.Plant }.distinctBy { it.subjectId }
        .map { it.subjectId to it.name }
        .sortedWith { a, b -> order.compare(a.second, b.second) }
    val roomChoices = AllPhotos.roomsWithPhotos(everything, plants, propagations, places)
        .sortedWith { a, b -> order.compare(a.name, b.name) }
    // Tags are on plants only, so a tag leaves cuttings out; the choices are the tags of pictured plants
    val pictured = everything.filter { it.kind == SubjectType.Plant }.mapTo(HashSet()) { it.subjectId }
    val tagChoices = AllPhotos.tags(plants, pictured).sortedWith(order)
    return { filter ->
        val tiles = if (filter.isEmpty) everything
            else AllPhotos.tiles(photos, plants, propagations, places, filter, language)
        AllPhotosPage(everything, AllPhotos.group(tiles, zone), plantChoices, roomChoices, tagChoices)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Filters(
    page: AllPhotosPage,
    plantId: String?, roomId: String?, tag: String?,
    pickPlant: (String?) -> Unit, pickRoom: (String?) -> Unit, pickTag: (String?) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChoice(
            stringResource(R.string.all_photos_plant_label), stringResource(R.string.all_photos_all_plants),
            plantId, page.plantChoices, onPick = pickPlant,
        )
        if (page.roomChoices.isNotEmpty()) FilterChoice(
            stringResource(R.string.all_photos_room_label), stringResource(R.string.all_photos_all_rooms),
            roomId, page.roomChoices.map { it.id to it.name }, onPick = pickRoom,
        )
        if (page.tagChoices.isNotEmpty()) FilterChoice(
            stringResource(R.string.all_photos_tag_label), stringResource(R.string.all_photos_all_tags),
            tag, page.tagChoices.map { it to it }, same = TagPageRules::same, onPick = pickTag,
        )
    }
}

/** A filter chip that opens a menu. What is picked has a tick, and the chip says which filter it is. */
@Composable
private fun FilterChoice(
    label: String, all: String, value: String?, choices: List<Pair<String, String>>,
    same: (String, String) -> Boolean = { a, b -> a == b },
    onPick: (String?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val picked = value != null
    val text = value?.let { chosen -> choices.firstOrNull { same(it.first, chosen) }?.second ?: chosen } ?: all
    val description = stringResource(R.string.all_photos_filter_value, label, text)
    Box {
        FilterChip(
            selected = picked,
            onClick = { open = true },
            label = { Text(text) },
            leadingIcon = if (picked) {
                { Icon(painterResource(R.drawable.ic_check), contentDescription = null, Modifier.size(FilterChipDefaults.IconSize)) }
            } else {
                null
            },
            modifier = Modifier.semantics { contentDescription = description },
        )
        DropdownMenu(open, { open = false }) {
            PickedItem(all, value == null) {
                onPick(null)
                open = false
            }
            for ((id, name) in choices) {
                PickedItem(name, value != null && same(id, value)) {
                    onPick(id)
                    open = false
                }
            }
        }
    }
}

/**
 * One photo in the grid. Only its thumbnail is read, never the full photo, and the label says whose
 * it is and when it was taken, so the image itself needs no words.
 */
@Composable
private fun AllPhotoTile(
    tile: PhotoTile, app: StiklingApplication, space: RecordSpace, revision: Long,
    zone: TimeZone, dayFormat: DateTimeFormatter, openPhoto: (SubjectType, String, String) -> Unit,
) {
    val cache = rememberPhotoCache()
    val label = stringResource(
        R.string.all_photos_tile_label, tile.name,
        dayFormat.format(tile.photo.takenAt.toLocalDateTime(zone).date.toJavaLocalDate()),
    )
    key(space, tile.photo.id) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.medium)
                .clickable(role = Role.Button) { openPhoto(tile.kind, tile.subjectId, tile.photo.id) }
                .semantics { contentDescription = label },
        ) {
            val targetPx = maxOf(
                if (constraints.hasBoundedWidth) constraints.maxWidth else 0,
                if (constraints.hasBoundedHeight) constraints.maxHeight else 0,
            )
            val maxPx = PhotoBitmapCache.bucketPx(targetPx, 384)
            val image by produceState<ImageBitmap?>(null, space, tile.photo.id, maxPx, revision) {
                value = withContext(Dispatchers.IO) { cache.decodeMedia(app.media, space, tile.photo.id, PhotoSize.Thumbnail, maxPx) }
            }
            val photo = image
            Box(
                Modifier.matchParentSize().background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                if (photo != null) {
                    Image(photo, contentDescription = null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                } else {
                    Icon(
                        painterResource(R.drawable.ic_plants), contentDescription = null,
                        Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}
