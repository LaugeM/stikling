package app.stikling.round

import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.model.Photo
import app.stikling.core.photos.ghostChoices
import app.stikling.core.plants.PlantPicture
import app.stikling.core.settings.SettingsReader
import app.stikling.core.settings.saveSetting
import app.stikling.core.sync.latestSettings
import app.stikling.core.today.WriteContext
import app.stikling.photos.PhotoMenuButton
import app.stikling.photos.PhotoResultLines
import app.stikling.photos.PhotoTarget
import app.stikling.photos.saveTarget
import app.stikling.plants.DiaryText
import app.stikling.plants.LocalPhoto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal typealias RoundCameraActions = @Composable (RoundCardUi, Boolean) -> Unit

// A slider release after rotating must not overtake one still saving from the old activity.
private val strengthWrites = Mutex()

internal fun saveCameraStrength(app: StiklingApplication, active: ActiveRecords, value: Int) {
    app.appScope.launch(start = CoroutineStart.UNDISPATCHED) {
        strengthWrites.withLock {
            withContext(Dispatchers.IO) {
                if (app.sync.state.value.active != active) return@withContext
                try {
                    val ctx = WriteContext(active.person, Clock.System.now(), TimeZone.currentSystemDefault(),
                        active.personId) { error("No new id") }
                    val changed = app.records.open().saveSetting(ctx, { app.sync.recheckSettings(active) }) {
                        check(app.sync.state.value.active == active)
                        setGhostOpacity(value)
                    }
                    if (changed) app.sync.localWrite(active)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Before the first safe settings sync, the slider still applies to this shot.
                }
            }
        }
    }
}

/** The dialog belongs to the visit, not to an entering/leaving animated card. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun roundCameraActions(visit: String, active: ActiveRecords, state: RoundUi,
    refresh: (String) -> Unit): RoundCameraActions {
    val activity = LocalActivity.current as MainActivity
    val app = activity.application as StiklingApplication
    val card = (state as? RoundUi.Going)?.card
    val target = card?.let {
        PhotoTarget(active.space, if (it.isPropagation) SubjectType.Propagation else SubjectType.Plant, it.key)
    }
    val space = active.space.id
    val hasCamera = remember { app.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    val photos by app.photos.state.collectAsStateWithLifecycle()
    val initialResult = rememberSaveable(visit, space) { app.photos.state.value.button?.id.orEmpty() }
    val result = photos.button?.takeIf { it.target == target && it.id != initialResult }
    val busy = target != null && target in photos.busy
    var openFor by rememberSaveable(visit, space) { mutableStateOf<String?>(null) }
    val view by app.collectionView.collectAsStateWithLifecycle()
    val token = target?.let(::saveTarget)
    // Camera settings are personal, even while the round is in a shared collection.
    var page by remember(target) { mutableStateOf<Pair<List<Photo>, Int>?>(null) }
    LaunchedEffect(target, view.revision, result?.id) {
        if (target != null && hasCamera) page = withContext(Dispatchers.IO) {
            val zone = TimeZone.currentSystemDefault()
            try {
                val store = app.records.open()
                val choices = store.ghostChoices(target.space, target.type, target.id, zone)
                val strength = try {
                    SettingsReader(store.latestSettings(active.person, zone)?.data).number("ghostOpacity") ?: 35
                } catch (e: CancellationException) { throw e } catch (_: Exception) { 35 }
                choices to strength
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList<Photo>() to 35
            }
        }
    }
    var refreshed by rememberSaveable(visit, space) { mutableStateOf<String?>(null) }
    val ready = state is RoundUi.Going && !state.busy
    LaunchedEffect(result?.id, ready) {
        if (ready && target != null && result != null && result.id != refreshed && result.added > 0) {
            refreshed = result.id
            if (openFor == token) openFor = null
            refresh(target.id)
        }
    }
    val choices = page?.first.orEmpty()
    val current = { active.canLog && app.sync.state.value.active == active }
    val close = { if (openFor == token) openFor = null }
    if (target != null && card != null && openFor == token && page != null && active.canLog) {
        val resources = LocalResources.current
        val language = stringResource(R.string.today_language)
        val dates = remember(resources, language) { DiaryText(resources, language) }
        val zone = TimeZone.currentSystemDefault()
        val today = Clock.System.now().toLocalDateTime(zone).date
        GhostCamera(target, choices, page!!.second, saveStrength = { strength ->
            page = choices to strength
            saveCameraStrength(app, active, strength)
        }, photos = app.photos, busy = busy,
            label = { resources.getString(R.string.round_camera_earlier, dates.date(it.takenAt.toLocalDateTime(zone).date, today)) },
            image = { picture, modifier, large ->
                LocalPhoto(app.media, active.space, PlantPicture(picture.id, picture.takenAt, null), card.name, modifier,
                    large = large, crop = !large, shape = RectangleShape, inRow = true, revision = view.revision,
                    fetchFull = { app.sync.fetchFullPhoto(active.space, it) }, instead = {})
            }, picker = { close(); if (current()) activity.photoLaunchers.chooseFromGallery(target) }, close = close)
    }
    return { shown, enabled ->
        if (target != null && shown.key == target.id && active.canLog) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PhotoMenuButton(stringResource(R.string.round_camera_photo), enabled && !busy,
                    onTake = { if (current()) activity.photoLaunchers.takePhoto(target) },
                    onChoose = { if (current()) activity.photoLaunchers.chooseFromGallery(target) })
                if (choices.isNotEmpty()) OutlinedButton(onClick = { if (current()) openFor = token },
                    enabled = enabled && !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.round_camera_same_angle))
                }
            }
            if (shown.photoToday) Text(stringResource(R.string.round_camera_added), style = MaterialTheme.typography.bodyMedium)
            if (result != null) PhotoResultLines(result, shown.name, null, false)
        }
    }
}
