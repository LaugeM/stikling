package app.stikling.round

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.stikling.Announced
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.core.model.Photo
import app.stikling.photos.PhotoTarget
import app.stikling.photos.Photos
import app.stikling.photos.cameraAllowed
import kotlin.math.roundToInt

internal typealias GhostImage = @Composable (Photo, Modifier, Boolean) -> Unit

internal typealias GhostSurface = @Composable (Modifier, (RoundLens?) -> Unit, () -> Unit) -> Unit
internal val LocalGhostSurface = staticCompositionLocalOf<GhostSurface> { { m, ready, fail -> GhostPreview(m, ready, fail) } }

@Composable
internal fun GhostCamera(
    target: PhotoTarget, choices: List<Photo>, initialStrength: Int, saveStrength: (Int) -> Unit,
    photos: Photos, busy: Boolean, label: (Photo) -> String, image: GhostImage,
    picker: () -> Unit, close: () -> Unit, onCaptured: () -> Unit = close,
    canCapture: () -> Boolean = { true }, preview: GhostSurface = LocalGhostSurface.current,
) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.cameraAllowed()) }
    var requested by rememberSaveable(target.space.id, target.id) { mutableStateOf(false) }
    var denied by rememberSaveable(target.space.id, target.id) { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        granted = yes
        denied = !yes
    }
    fun ask() {
        requested = true
        permission.launch(Manifest.permission.CAMERA)
    }
    LaunchedEffect(Unit) { if (!granted && !requested) ask() }
    LifecycleResumeEffect(target) {
        val now = context.cameraAllowed()
        if (granted && !now) denied = true
        granted = now
        if (granted) denied = false
        onPauseOrDispose {}
    }

    var selected by rememberSaveable(target.space.id, target.id) { mutableStateOf(choices.firstOrNull()?.id) }
    val earlier = choices.find { it.id == selected } ?: choices.firstOrNull()
    var ghost by rememberSaveable(target.space.id, target.id) { mutableStateOf(true) }
    var strength by rememberSaveable(target.space.id, target.id) { mutableIntStateOf(initialStrength.coerceIn(10, 70)) }
    var unavailable by remember { mutableStateOf(false) }
    var lens by remember { mutableStateOf<RoundLens?>(null) }
    var taking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val shutter = {
        val camera = lens
        if (!taking && !busy && camera != null && canCapture()) {
            taking = true
            error = false
            camera.take(context, photos, target, saved = onCaptured, failed = {
                error = true
                taking = false
            })
        }
    }
    // A round writes straight to the subject and must finish. A profile instead abandons
    // this candidate in the inbox on an explicit Close, also across rotation.
    val leave = { if (!taking || target.draft) close() }
    Dialog(leave, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        StiklingTheme(dark = true) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                val cameraLabel = stringResource(R.string.round_camera_title)
                BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                    .windowInsetsPadding(WindowInsets.safeDrawing).semantics { paneTitle = cameraLabel }) {
                    val stage: @Composable (Modifier) -> Unit = { modifier ->
                        Box(modifier, contentAlignment = Alignment.Center) {
                            if (granted && !unavailable) {
                                preview(Modifier.fillMaxSize(), { lens = it }, { unavailable = true })
                                if (ghost && earlier != null) image(earlier, Modifier.fillMaxSize().alpha(strength / 100f)
                                    .clearAndSetSemantics {}, true)
                            }
                            if (!denied && !unavailable && lens == null) Announced {
                                Text(stringResource(R.string.round_camera_starting), Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center)
                            }
                            IconButton(leave, Modifier.align(Alignment.TopStart).padding(4.dp)
                                .background(MaterialTheme.colorScheme.background.copy(alpha = 0.8f), CircleShape)) {
                                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.round_camera_close),
                                    tint = MaterialTheme.colorScheme.onBackground)
                            }
                        }
                    }
                    val panel: @Composable (Modifier) -> Unit = { modifier ->
                        Column(modifier.verticalScroll(rememberScrollState()).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (denied || unavailable) {
                                Announced { Text(stringResource(if (denied) R.string.round_camera_denied else R.string.round_camera_unavailable)) }
                                if (denied) Button(onClick = ::ask) { Text(stringResource(R.string.round_camera_retry)) }
                                OutlinedButton(onClick = picker, enabled = !busy && !taking) { Text(stringResource(R.string.round_camera_picker)) }
                            } else {
                                if (choices.size > 1) LazyRow(Modifier.fillMaxWidth().selectableGroup(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(choices, key = { it.id }) { item ->
                                        val on = earlier?.id == item.id
                                        val description = label(item)
                                        val shape = RoundedCornerShape(8.dp)
                                        Box(Modifier.size(52.dp).selectable(on, role = Role.RadioButton) { selected = item.id }
                                            .semantics { contentDescription = description }
                                            .border(if (on) 2.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.outlineVariant, shape).padding(2.dp)) {
                                            image(item, Modifier.fillMaxSize().clearAndSetSemantics {}, false)
                                        }
                                    }
                                }
                                if (earlier != null) {
                                    FilterChip(ghost, { ghost = !ghost }, { Text(stringResource(R.string.round_camera_ghost)) })
                                    val strengthLabel = stringResource(R.string.round_camera_strength)
                                    val locale = LocalResources.current.configuration.locales[0]
                                    val percent = remember(strength, locale) {
                                        java.text.NumberFormat.getPercentInstance(locale).format(strength / 100.0)
                                    }
                                    Slider(value = strength.toFloat(), onValueChange = { strength = it.roundToInt() },
                                        enabled = ghost, valueRange = 10f..70f, steps = 11,
                                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = strengthLabel; stateDescription = percent },
                                        onValueChangeFinished = { saveStrength(strength) })
                                }
                                if (error) Announced { Text(stringResource(R.string.round_camera_save_failed)) }
                                // A busy system camera may wait to reopen rather than report a terminal failure.
                                if (granted && lens == null) OutlinedButton(onClick = picker, enabled = !busy && !taking) {
                                    Text(stringResource(R.string.round_camera_picker))
                                }
                                IconButton(shutter, Modifier.align(Alignment.CenterHorizontally).size(64.dp)
                                    .border(2.dp, MaterialTheme.colorScheme.onBackground, CircleShape),
                                    enabled = lens != null && !taking && !busy) {
                                    Icon(painterResource(R.drawable.ic_camera), stringResource(R.string.round_camera_shutter))
                                }
                            }
                        }
                    }
                    val width = maxWidth
                    val height = maxHeight
                    if (width >= 720.dp || width > height) {
                        Row(Modifier.fillMaxSize()) {
                            stage(Modifier.weight(1f).fillMaxHeight())
                            panel(Modifier.width(minOf(width * 0.48f, 320.dp)).fillMaxHeight())
                        }
                    } else Column(Modifier.fillMaxSize()) {
                        stage(Modifier.weight(1f).fillMaxWidth())
                        panel(Modifier.fillMaxWidth().heightIn(max = height * 0.62f))
                    }
                }
            }
        }
    }
}
