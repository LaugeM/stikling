package app.stikling.sharing

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.plants.LocalPhoto
import app.stikling.problems.*
import app.stikling.today.SubjectNames
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Composable
internal fun VisibilityScreen(
    store: RecordStore, active: ActiveRecords, isCurrent: () -> Boolean, saved: () -> Unit,
    language: String, onBack: () -> Unit,
) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf(emptyList<PublicItem>()) }
    var busy by remember { mutableStateOf(false) }
    var readFailed by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var again by remember { mutableIntStateOf(0) }
    val revision by app.collectionView.collectAsState()
    val turns = remember { Mutex() }
    var search by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    suspend fun read() {
        list = withContext(Dispatchers.Default) { publicItems(store, active, language, SubjectNames(app.resources)) }
        readFailed = false
    }
    fun save(row: RawRecord, visible: Boolean) {
        if (busy || !isCurrent()) return
        busy = true
        saveFailed = false
        scope.launch {
            try {
                turns.withLock {
                    withContext(Dispatchers.Default) { setVisibility(store, active, isCurrent, saved, row, visible) }
                    read()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                saveFailed = true
            } finally {
                busy = false
            }
        }
    }
    // A sync can bring newer versions, and only the version that is shown can be saved over.
    LaunchedEffect(active, revision, again) {
        try {
            turns.withLock { read() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            readFailed = true
        }
    }
    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            BackButton(stringResource(R.string.publish_title), onBack)
            Title(stringResource(R.string.publish_visibility))
            Muted(stringResource(R.string.publish_visibility_hint))
            Field(stringResource(R.string.publish_find), search, { search = it })
        }
        if (readFailed || saveFailed) stickyHeader {
            Panel {
                ErrorLine(stringResource(R.string.publish_visibility_error))
                PrimaryButton(stringResource(R.string.publish_retry), !busy, { saveFailed = false; again++ })
            }
        }
        items(list.filter { it.name.contains(search.trim(), true) }, key = { it.row.key.kind + it.row.key.id }) { item ->
            Panel {
                val id = item.row.key.id
                CheckRow(item.name, !item.hidden, { save(item.row, it) },
                    stringResource(if (item.propagation) R.string.publish_cutting else R.string.publish_plant))
                if (item.photos.isNotEmpty()) {
                    SecondaryButton(stringResource(R.string.publish_photos, item.photoIds.size, item.photos.size),
                        !busy, { expanded = if (expanded == id) null else id })
                    if (expanded == id) for ((index, photo) in item.photos.withIndex()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            LocalPhoto(app.media, active.space, PlantPicture(photo.key.id, null, null), item.name, Modifier.size(88.dp))
                            CheckRow(stringResource(R.string.publish_photo, index + 1), !photo.hidden(), { save(photo, it) })
                        }
                    }
                }
            }
        }
    }
}
