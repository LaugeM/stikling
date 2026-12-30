package app.stikling.round

import android.util.Log
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.photos.PhotoAlbum
import app.stikling.core.plants.PlantPicture
import app.stikling.core.settings.saveSetting
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.latestSettings
import app.stikling.core.today.WriteContext
import app.stikling.photos.*
import app.stikling.plants.PagePhotos
import kotlin.time.Clock
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

@Composable
internal fun RoundCamera(active: ActiveRecords, state: RoundUi.Going) = key(active.space.id, state.card.key) {
    val activity = LocalActivity.current as? MainActivity ?: return@key
    val app = activity.application as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    if (sync.active != active || !active.canLog) return@key
    val card = state.card
    val target = PhotoTarget(active.space, if (card.isPropagation) SubjectType.Propagation else SubjectType.Plant, card.key)
    val pictures by app.photos.state.collectAsStateWithLifecycle()
    val view by app.collectionView.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf(false) }
    var choices by remember { mutableStateOf(emptyList<PlantPicture>()) }
    var opacity by remember { mutableIntStateOf(35) }
    val zone = remember { TimeZone.currentSystemDefault() }
    LaunchedEffect(view.revision) {
        try {
            val store = app.records.open()
            choices = withContext(Dispatchers.Default) {
                PhotoAlbum(store, target.key, active.role ?: CollectionRole.Editor, active.personId).ghosts(zone)
            }
            val saved = store.latestSettings(active.person, zone)?.data?.webField("ghostOpacity") as? JsonPrimitive
            opacity = saved?.intOrNull?.coerceIn(10, 70) ?: 35
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Round", "Could not read the previous photos or camera preference.", e)
        }
    }
    FlowRow {
        AddPhotoButton(target in pictures.busy, pictures.button?.takeIf { it.target == target },
            { activity.photoLaunchers.takePhoto(target) }, { activity.photoLaunchers.chooseFromGallery(target) },
            enabled = !state.busy, missing = pictures.missingFor(target), onMissingSeen = app.photos::missingSeen)
        if (choices.isNotEmpty()) TextButton({ open = true }, enabled = !state.busy && target !in pictures.busy) {
            Text(stringResource(R.string.round_align_photo))
        }
    }
    val lock = remember { Mutex() }
    if (open && choices.isNotEmpty()) {
        val pages = remember { PagePhotos(app.media, active.space) { app.sync.fetchFullPhoto(active.space, it) } }
        GhostCamera(pages, choices, target, card.name, opacity, saveOpacity = { strength ->
            opacity = strength
            app.appScope.launch {
                lock.withLock {
                    try {
                        val context = WriteContext(active.person, Clock.System.now(), zone, active.personId) { error("Settings already have an id.") }
                        if (app.records.open().saveSetting(context, { app.sync.recheckSettings(active) }) {
                                check(app.sync.state.value.active == active)
                                setGhostOpacity(strength)
                            }) app.sync.localWrite(active)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("Round", "Could not save the camera preference.", e)
                    }
                }
            }
        }, pick = { activity.photoLaunchers.chooseFromGallery(target) }, close = { open = false })
    }
}
