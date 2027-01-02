package app.stikling.pots

import app.stikling.displayFormats
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.plants.PlantPicture
import app.stikling.core.pots.LibraryRow
import app.stikling.core.photos.PhotoMark
import app.stikling.core.photos.visiblePhotoMarks
import app.stikling.core.storage.RecordKey
import app.stikling.plants.MarkLayer
import app.stikling.photos.AddPhotoButton
import app.stikling.photos.PhotoTarget
import app.stikling.photos.WaitingPhoto
import app.stikling.plantform.ChipLabel
import app.stikling.plantform.PhotoTile
import app.stikling.plantform.WaitingPhotoTile
import app.stikling.plants.LocalPhoto
import app.stikling.plants.Meta
import app.stikling.rooms.Hint
import app.stikling.rooms.Message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PotFormPhotos(
    app: StiklingApplication, collection: CollectionView, target: PhotoTarget, stored: List<String>,
    kept: Set<String>, waiting: List<WaitingPhoto>, saving: Boolean, remove: (String) -> Unit,
) {
    val photos by app.photos.state.collectAsStateWithLifecycle()
    val busy = target in photos.busy
    val enabled = !saving && !busy
    ChipLabel(stringResource(R.string.plant_form_photos))
    if (stored.isNotEmpty() || waiting.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (photo in waiting) key(photo.id) {
                WaitingPhotoTile(photo, enabled, { app.photos.drop(target, listOf(photo.id)) }, R.string.pots_photo_alt)
            }
            for (id in stored) key(id) {
                PhotoTile(enabled, remove = if (id in kept) null else ({ remove(id) })) {
                    LocalPhoto(app.media, collection.space, PlantPicture(id, null, null),
                        stringResource(R.string.pots_photo_alt), Modifier.fillMaxSize(), revision = collection.revision)
                }
            }
        }
    }
    val activity = LocalActivity.current as? MainActivity
    if (activity != null) AddPhotoButton(
        busy = busy, result = photos.button?.takeIf { it.target == target },
        onTake = { activity.photoLaunchers.takePhoto(target) },
        onChoose = { activity.photoLaunchers.chooseFromGallery(target) },
        enabled = enabled, missing = photos.missingFor(target), onMissingSeen = app.photos::missingSeen,
    )
    Hint(stringResource(R.string.pots_photo_hint))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PotPhotoViewer(
    app: StiklingApplication, collection: CollectionView, row: LibraryRow, busy: Boolean, failed: Boolean,
    selected: String?, select: (String) -> Unit, cover: (String) -> Unit, remove: (String) -> Unit, edit: (PlantPicture, Boolean) -> Unit, close: () -> Unit,
) {
    val pager = key(row.potId, row.photos) {
        val first = row.photos.indexOf(selected).takeIf { it >= 0 } ?: row.viewerStart ?: 0
        rememberPagerState(initialPage = first) { row.photos.size }
    }
    val scope = rememberCoroutineScope()
    var deleting by rememberSaveable(collection.space.id, row.potId) { mutableStateOf<String?>(null) }
    var showMarks by rememberSaveable(collection.space.id, row.potId) { mutableStateOf(true) }
    val current = row.photos.getOrNull(pager.currentPage)
    LaunchedEffect(pager, current) { current?.let(select) }
    fun turn(step: Int) {
        val count = row.photos.size
        if (count > 1) scope.launch { pager.animateScrollToPage((pager.currentPage + step + count) % count) }
    }
    val annotations by key(collection.space, current, collection.revision) {
        produceState(emptyList<PhotoMark>() to false) {
            val id = current ?: return@produceState
            try {
                value = withContext(Dispatchers.IO) { app.records.open().visiblePhotoMarks(RecordKey(collection.space, "photos", id)) } to false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                value = emptyList<PhotoMark>() to true
            }
        }
    }
    val locale = LocalConfiguration.current.locales[0]
    val formats = displayFormats
    val dateFormatter = remember(locale, formats.dates) { formats.fullDate(locale) }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.pots_photos_of, row.family), style = MaterialTheme.typography.titleLarge)
            HorizontalPager(pager, Modifier.fillMaxWidth().height(320.dp), key = { row.photos[it] }) { index ->
                LocalPhoto(app.media, collection.space, row.pictures[row.photos[index]], row.family,
                    Modifier.fillMaxSize(), large = true, crop = false, revision = collection.revision,
                    fetchFull = { app.sync.fetchFullPhoto(collection.space, it) },
                    fitted = { if (row.photos[index] == current && showMarks) MarkLayer(annotations.first) })
            }
            if (current != null) {
                val picture = row.pictures[current]
                val count = stringResource(R.string.plant_page_photo_count,
                    (pager.currentPage + 1).toString(), row.photos.size.toString())
                val date = picture?.takenAt?.let {
                    dateFormatter.format(java.time.Instant.ofEpochMilli(it.toEpochMilliseconds()).atZone(java.time.ZoneId.systemDefault()))
                }
                Meta(listOfNotNull(count, date).joinToString(" · "))
                picture?.description?.takeIf { it.isNotBlank() }?.let { Text(it) }
            }
            if (annotations.second) Message(stringResource(R.string.plants_failed), error = true)
            if (annotations.first.isNotEmpty()) TextButton({ showMarks = !showMarks }) {
                Text(stringResource(if (showMarks) R.string.viewer_hide else R.string.viewer_show))
            }
            if (failed) Message(stringResource(R.string.act_save_failed), error = true)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (row.photos.size > 1) IconButton(
                    onClick = { turn(-1) },
                ) {
                    Icon(painterResource(R.drawable.ic_chevron_left), stringResource(R.string.plant_page_photo_previous))
                }
                if (current == row.coverId) Text(stringResource(R.string.pots_cover))
                else if (current != null) TextButton(onClick = { cover(current) }, enabled = !busy) {
                    Text(stringResource(R.string.pots_use_cover))
                }
                if (row.photos.size > 1) IconButton(
                    onClick = { turn(1) },
                ) {
                    Icon(painterResource(R.drawable.ic_chevron_right), stringResource(R.string.plant_page_photo_next))
                }
            }
            current?.let { row.pictures[it] }?.let { photo ->
                FlowRow(horizontalArrangement = Arrangement.Center) {
                    TextButton({ edit(photo, false) }, enabled = !busy) {
                        Text(stringResource(if (photo.description.isNullOrEmpty()) R.string.viewer_caption else R.string.pot_photo_edit_description))
                    }
                    TextButton({ edit(photo, true) }, enabled = !busy) { Text(stringResource(R.string.viewer_frame)) }
                }
            }
            TextButton(onClick = { deleting = current }, enabled = !busy && current != null && current !in row.keptPhotos) {
                Text(stringResource(R.string.pots_remove_photo), color = MaterialTheme.colorScheme.error)
            }
            TextButton(onClick = close) { Text(stringResource(R.string.act_close)) }
        }
    }
    deleting?.let { id ->
        AlertDialog(onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.pots_delete_photo)) },
            confirmButton = {
                TextButton(onClick = { deleting = null; remove(id) }, enabled = !busy && id in row.photos && id !in row.keptPhotos) {
                    Text(stringResource(R.string.ci_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.plant_actions_cancel)) }
            })
    }
}
