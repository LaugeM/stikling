package app.stikling.plants

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.Announced
import app.stikling.CollectionView
import app.stikling.StiklingApplication
import app.stikling.R
import app.stikling.core.plants.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.latestSettings
import app.stikling.core.wishes.WishNames
import app.stikling.core.settings.SettingsReader
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import app.stikling.dictionary.everydayLanguage
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json

@Composable
internal fun rememberDisplay(app: StiklingApplication, space: String): MutableState<PlantDisplay> {
    val preferences = remember { app.getSharedPreferences("plant-list", Context.MODE_PRIVATE) }
    val saver = Saver<PlantDisplay, String>({ Json.encodeToString(it) }, { Json.decodeFromString(it) })
    val state = rememberSaveable(space, stateSaver = saver) {
        mutableStateOf(preferences.getString(space, null)?.let {
            try { Json.decodeFromString<PlantDisplay>(it) } catch (_: IllegalArgumentException) { null }
        } ?: PlantDisplay())
    }
    LaunchedEffect(space, state.value) {
        preferences.edit().putString(space, Json.encodeToString(state.value)).apply()
    }
    return state
}

@Composable
internal fun ViewsDialog(app: StiklingApplication, view: CollectionView, views: PlantViews,
                         query: PlantQuery, display: PlantDisplay, canEdit: Boolean,
                         close: () -> Unit, apply: (SavedPlantView) -> Unit) {
    val scope = rememberCoroutineScope()
    val danish = stringResource(R.string.today_language) == "da"
    var name by rememberSaveable(view.space.id) { mutableStateOf("") }
    var message by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var removed by rememberSaveable(view.space.id) { mutableStateOf<List<String>>(emptyList()) }
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val active = sync.active
    // Hold the version seen when the name was typed, even across a pull or rotation.
    val opened = rememberSaveable(name) { views.named(name)?.record?.json.orEmpty() }
    val existing = opened.takeIf { it.isNotEmpty() }?.let { SavedPlantView(RawRecord.read(view.space, "savedViews", it)) }
    fun write(deleting: RawRecord? = null, undo: Boolean = false) {
        if (busy || active == null || !active.canEdit || active.space != view.space) return
        busy = true
        message = 0
        val title = name
        scope.launch {
            try {
                val store = app.records.open()
                val (_, receipt) = store.saveWrites(
                    isCurrent = { app.sync.state.value.active == active && active.canEdit },
                    saved = { app.sync.localWrite(active) },
                ) {
                    val current = PlantViews(store.list(view.space, "savedViews"), danish)
                    val context = WriteContext(view.space, Clock.System.now(), TimeZone.currentSystemDefault(),
                        active.personId) { Uuid.random().toString() }
                    val role = CollectionRole.Editor
                    val writes = when {
                        undo -> {
                            val records = removed.map { RawRecord.read(view.space, "savedViews", it) }
                            current.undo(records.first(), records.last(), context, role)
                        }
                        deleting != null -> current.delete(deleting, context, role)
                        else -> current.save(existing?.record, title, query, display, context, role)
                    }
                    val deleted = deleting?.let { it.editToSave((writes.single() as RecordWrite.Edit).edits) }
                    writes to deleted
                }
                if (deleting != null && receipt != null) removed = listOf(deleting.json, receipt.json)
                else {
                    if (undo) removed = emptyList() else name = ""
                    message = R.string.list_viewsaved
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: ViewChanged) {
                message = R.string.list_changed
            } catch (_: Exception) {
                message = R.string.list_failed
            } finally { busy = false }
        }
    }
    ListSheet(stringResource(R.string.list_savedviews), close, busy) {
        LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (canEdit) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.list_savewhatshown))
                    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                        label = { Text(stringResource(R.string.list_col_name)) })
                    existing?.let { Meta(stringResource(R.string.list_replaces, it.name)) }
                    Button({ write() }, enabled = !busy && name.isNotBlank()) { Text(stringResource(R.string.plant_form_save)) }
                }
            }
            if (message != 0) item { Announced { Text(stringResource(message)) } }
            if (canEdit && removed.isNotEmpty()) item {
                val old = SavedPlantView(RawRecord.read(view.space, "savedViews", removed.first()))
                Announced { Text(stringResource(R.string.list_deleted, old.name)) }
                TextButton({ write(undo = true) }, enabled = !busy) { Text(stringResource(R.string.list_viewundo)) }
            }
            if (views.views.isEmpty()) item { Meta(stringResource(R.string.list_viewsempty)) }
            items(views.views, key = { it.record.key.id }) { saved ->
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton({ apply(saved) }, enabled = !busy) { Text(saved.name) }
                    if (canEdit) TextButton({ write(deleting = saved.record) }, enabled = !busy) {
                        Text(stringResource(R.string.list_delete, saved.name))
                    }
                }
            }
        }
    }
}

internal data class ListSnapshot(val plants: PlantList, val order: PlantOrder, val views: PlantViews, val units: PlantFormUnits,
    val collectorCode: String? = null, val collectorIds: Set<String> = emptySet(),
    /** The wishes as stored and what plants are called, for the search that lists the ones on the wishlist. */
    val wishes: List<RawRecord> = emptyList(), val wishNames: WishNames = WishNames.None)

internal suspend fun loadList(app: StiklingApplication, view: CollectionView, language: String, logs: Boolean): ListSnapshot {
    val store = app.records.open()
    val zone = TimeZone.currentSystemDefault()
    val active = app.sync.state.value.active?.takeIf { it.space == view.space }
    val everyday = app.names.everyday(active?.let { store.everydayLanguage(it, language, zone) } ?: language)
    val reader = PlantReader(store, view.space, zone)
    val plants = reader.load(language)
    val order = PlantOrder(plants, language, zone, if (logs) reader.activity() else emptyMap(), everyday::of)
    val units = SettingsReader(active?.let { store.latestSettings(it.person, zone)?.data }).units.copy(danish = language == "da")
    val wishes = store.list(view.space, "wishes")
    val wishNames = app.names.forWishes(language)
    return ListSnapshot(plants, order, PlantViews(store.list(view.space, "savedViews"), language == "da"), units,
        wishes = wishes, wishNames = wishNames)
}
