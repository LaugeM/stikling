package app.stikling.today

import android.content.pm.PackageManager
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import app.stikling.ActiveRecords
import app.stikling.Announced
import app.stikling.R
import app.stikling.core.today.BoardAction
import app.stikling.core.today.BoardChanged
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.today.LostMode
import app.stikling.edits.sheetOwner
import app.stikling.photos.PhotoResult
import app.stikling.photos.PhotoLaunchers
import app.stikling.photos.PhotoTarget
import app.stikling.photos.ProfileAngleCamera
import app.stikling.photos.profileReferences
import app.stikling.photos.readTarget
import app.stikling.photos.saveTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

internal data class BoardNotice(val text: String, val day: LocalDate, val error: Boolean = false,
                               val focus: String? = null, val moveFocus: Boolean = true)
internal interface TodayButtonActions {
    val owner: ActiveRecords
    val busy: Boolean
    val notice: BoardNotice?
    val waterReplies: List<WaterReply> get() = emptyList()
    fun dismiss()
    fun focused(message: BoardNotice) {}
    fun perform(day: LocalDate, action: BoardAction, name: String, next: String? = null, place: WaterPlace? = null, finished: (Boolean) -> Unit = {})
    val photoResult: PhotoResult? get() = null
    val photoName: String? get() = null
    val cameraBusy: Boolean get() = false
    val sameAngle: ((PhotoButtonRow) -> Unit)? get() = null
    fun hidePhoto() {}
    fun camera(type: SubjectType, id: String, name: String)
}
internal val LocalTodayButtons = compositionLocalOf<TodayButtonActions?> { null }
internal val LocalButtonBoard = compositionLocalOf<TodayButtonsBoard?> { null }

@Composable
internal fun rememberTodayButtons(app: StiklingApplication, active: ActiveRecords?, photos: PhotoLaunchers, reload: () -> Unit): TodayButtonActions? {
    val scope = rememberCoroutineScope()
    val onReload by rememberUpdatedState(reload)
    val photosState by app.photos.state.collectAsState()
    val answered = rememberWaterReplies(active)
    // Android may recreate the Activity while the camera is open. Keep its feedback with the person who took it.
    val cameraFor = key(active?.sheetOwner) { rememberSaveable { mutableStateOf<String?>(null) } }
    val cameraName = key(active?.sheetOwner) { rememberSaveable { mutableStateOf<String?>(null) } }
    val before = key(active?.sheetOwner) { rememberSaveable { mutableStateOf<String?>(null) } }
    val device = remember(app) { app.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var angle by key(active?.sheetOwner) { rememberSaveable { mutableStateOf<String?>(null) } }
    val actions = remember(active) {
        active?.let { ownerAtOpen -> object : TodayButtonActions {
            override val owner = ownerAtOpen
            override val waterReplies get() = answered.value
            override var busy by mutableStateOf(false)
            override var notice by mutableStateOf<BoardNotice?>(null)
            override fun dismiss() { notice = null }
            override fun focused(message: BoardNotice) { if (notice === message) notice = message.copy(moveFocus = false) }

            override fun perform(day: LocalDate, action: BoardAction, name: String, next: String?, place: WaterPlace?, finished: (Boolean) -> Unit) {
                if (busy || app.sync.state.value.active != owner) return
                busy = true
                notice = null
                scope.launch {
                    val count = try {
                        withContext(Dispatchers.IO) {
                            TodayButtonStore(app.records.open(), owner, { app.sync.state.value.active }, { app.sync.localWrite(owner) },
                                clock = app.todayClock, language = app.getString(R.string.today_language)).perform(day, action)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (app.sync.state.value.active != owner) return@launch
                        val changed = e is BoardChanged
                        val text = when {
                            changed && action is BoardAction.Reset -> R.string.td_button_lost_changed
                            changed -> R.string.td_button_changed
                            else -> R.string.td_button_failed
                        }
                        notice = BoardNotice(app.getString(text), day, error = true)
                        if (changed) {
                            finished(false)
                            onReload()
                        }
                        return@launch
                    } finally {
                        busy = false
                    }
                    // Closing a saved choice and refreshing it is not part of the save: never invite a second write.
                    if (app.sync.state.value.active != owner) return@launch
                    val words = when (action) {
                        is BoardAction.Delay -> app.getString(R.string.td_button_today_put_off_announce, name)
                        is BoardAction.Empty -> app.getString(R.string.td_button_today_emptied_announce, name)
                        is BoardAction.Changed -> app.getString(R.string.td_button_today_water_changed_announce, name)
                        is BoardAction.Reset -> {
                            val over = action.mode == LostMode.StartOver
                            if (count == 0) app.getString(if (over) R.string.td_button_lost_track_already else R.string.td_button_not_logged_nothing)
                            else app.resources.getQuantityString(
                                if (over) R.plurals.td_button_lost_track_saved_plants else R.plurals.td_button_not_logged_saved_plants, count, count)
                        }
                        is BoardAction.UndoWaterDelay -> app.getString(R.string.td_button_undone)
                    }
                    if (action is BoardAction.Delay && place != null && action.target.key.startsWith("water:")) {
                        action.days?.let { days ->
                            val reply = WaterReply(day, action.target.key, day.plus(days, DateTimeUnit.DAY), place.coming, place.index)
                            answered.value = answered.value.filter { it.day == day && it.key != reply.key } + reply
                        }
                    } else if (action is BoardAction.UndoWaterDelay) {
                        answered.value = answered.value.filter { it.day == day && it.key != action.key }
                    }
                    notice = BoardNotice(words, day, focus = next)
                    finished(true)
                    onReload()
                }
            }

            override val photoResult get() = photosState.button?.takeIf {
                cameraFor.value != null && it.target?.let(::saveTarget) == cameraFor.value && it.id != before.value
            }
            override val photoName get() = cameraName.value
            override val cameraBusy get() = photos.cameraOpen || photosState.busy.isNotEmpty()
            override fun hidePhoto() { cameraFor.value = null; cameraName.value = null }
            override val sameAngle: ((PhotoButtonRow) -> Unit)? = if (device && owner.canLog) { photo ->
                if (photo.hasEarlierPhoto) start(photo.type, photo.row.key, photo.row.name, true)
            } else null
            override fun camera(type: SubjectType, id: String, name: String) = start(type, id, name, false)
            private fun start(type: SubjectType, id: String, name: String, overlay: Boolean) {
                if (app.sync.state.value.active != owner || !owner.canLog || cameraBusy || angle != null) return
                val target = PhotoTarget(owner.space, type, id)
                cameraFor.value = saveTarget(target)
                cameraName.value = name
                before.value = photosState.button?.id
                if (overlay) angle = cameraFor.value else photos.takePhoto(target)
            }
        } }
    }
    // Keep the camera above the list. A refresh can move or remove the row during capture.
    val token = angle
    if (token != null && actions != null && actions.owner.canLog && device) key(token) {
        val owner = actions.owner
        val target = remember(token) { readTarget(token) }
        val view by app.collectionView.collectAsState()
        val earlier = profileReferences(app, owner, target, true, view.revision, null)
        var recovered by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            app.photos.load().join()
            recovered = true
        }
        val close = { if (angle == token) angle = null }
        val current = { angle == token && owner == app.sync.state.value.active && owner.space == target.space &&
            app.photos.state.value.let { inbox ->
                inbox.busy.isEmpty() && inbox.button?.let { it.target == target && it.id != before.value } != true
            } }
        // A restored shutter may already have handed its JPEG to the inbox.
        if (actions.photoResult != null || earlier?.photos?.isEmpty() == true || target.space != owner.space) {
            LaunchedEffect(token) { close() }
        } else if (!recovered || earlier == null) {
            AlertDialog(onDismissRequest = close, confirmButton = {},
                title = { Text(stringResource(R.string.profile_angle_title)) },
                text = { Announced { Text(stringResource(R.string.photos_loading)) } })
        } else {
            ProfileAngleCamera(app, owner, target, target, earlier, view.revision, actions.cameraBusy,
                canCapture = current, picker = {
                    if (current()) {
                        close()
                        photos.chooseFromGallery(target)
                    }
                }, close = close, onCaptured = close)
        }
    }
    return actions
}
