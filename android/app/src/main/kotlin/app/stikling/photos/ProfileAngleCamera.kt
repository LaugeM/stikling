package app.stikling.photos

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.model.Photo
import app.stikling.core.photos.ghostChoices
import app.stikling.core.plants.PlantPicture
import app.stikling.core.settings.SettingsReader
import app.stikling.core.sync.latestSettings
import app.stikling.plants.DiaryText
import app.stikling.plants.LocalPhoto
import app.stikling.round.GhostCamera
import app.stikling.round.saveCameraStrength
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal data class Earlier(val photos: List<Photo>, val opacity: Int)

@Composable
internal fun profileReferences(app: StiklingApplication, active: ActiveRecords, subject: PhotoTarget,
    device: Boolean, revision: Long, added: String?): Earlier? {
    // Always read history for the existing subject, never for a temporary inbox token.
    var earlier by remember(subject, active) { mutableStateOf<Earlier?>(null) }
    LaunchedEffect(active, subject, device, revision, added) {
        if (device && app.sync.state.value.active == active) earlier = withContext(Dispatchers.IO) {
            val zone = TimeZone.currentSystemDefault()
            try {
                val store = app.records.open()
                val choices = store.ghostChoices(subject.space, subject.type, subject.id, zone)
                val strength = try {
                    SettingsReader(store.latestSettings(active.person, zone)?.data).number("ghostOpacity") ?: 35
                } catch (e: CancellationException) { throw e } catch (_: Exception) { 35 }
                Earlier(choices, strength)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { Earlier(emptyList(), 35) }
        }
    }
    return earlier
}

@Composable
internal fun ProfileAngleCamera(app: StiklingApplication, active: ActiveRecords, subject: PhotoTarget, next: PhotoTarget,
    earlier: Earlier, revision: Long, busy: Boolean, canCapture: () -> Boolean, picker: () -> Unit, close: () -> Unit, onCaptured: () -> Unit) {
    val res = LocalResources.current
    val language = stringResource(R.string.today_language)
    val dates = remember(res, language) { DiaryText(res, language) }
    val zone = TimeZone.currentSystemDefault()
    val today = Clock.System.now().toLocalDateTime(zone).date
    GhostCamera(next, earlier.photos, earlier.opacity, { saveCameraStrength(app, active, it) }, app.photos, busy,
        label = { res.getString(R.string.round_camera_earlier, dates.date(it.takenAt.toLocalDateTime(zone).date, today)) },
        image = { picture, m, large ->
            LocalPhoto(app.media, subject.space, PlantPicture(picture.id, picture.takenAt, null), "", m,
                large = large, crop = !large, shape = RectangleShape, inRow = true, revision = revision, instead = {})
        }, canCapture = canCapture, picker = picker, close = close, onCaptured = onCaptured)
}
