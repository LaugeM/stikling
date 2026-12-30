package app.stikling.photos

import android.Manifest
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.stikling.R
import app.stikling.StiklingApplication
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.camera.core.CameraState
import androidx.lifecycle.Observer
import app.stikling.core.plants.PlantPicture
import app.stikling.plants.PagePhotos
import java.io.IOException
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Stikling's own camera, full screen, for taking a photo at the same angle as an earlier one. A faint copy of the
 * chosen earlier photo lies over the live picture. The shot is stored with [Photos] and handed on as it is; the page
 * decides where it goes. Denied access or a camera that won't start offers a retry and the phone's own picker.
 */
@Composable
internal fun GhostCamera(
    photos: PagePhotos,
    choices: List<PlantPicture>,
    target: PhotoTarget,
    name: String,
    opacity: Int,
    saveOpacity: (Int) -> Unit,
    pick: () -> Unit,
    close: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as StiklingApplication
    val lifecycleOwner = LocalLifecycleOwner.current
    val zone = TimeZone.currentSystemDefault()

    // Stable references for callbacks that outlive a recomposition
    val currentSaveOpacity by rememberUpdatedState(saveOpacity)
    val currentPick by rememberUpdatedState(pick)
    val currentClose by rememberUpdatedState(close)

    // What the person picked, saved across rotation
    var selectedId by rememberSaveable { mutableStateOf(choices.firstOrNull()?.id) }
    var ghostOn by rememberSaveable { mutableStateOf(true) }
    var slideOpacity by rememberSaveable { mutableIntStateOf(opacity.coerceIn(10, 70)) }

    // Camera state
    var denied by rememberSaveable { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    var cameraActive by remember { mutableStateOf(context.cameraAllowed()) }
    var bound by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var saveFailed by rememberSaveable { mutableStateOf(false) }

    val selected = choices.firstOrNull { it.id == selectedId }
    val fraction = slideOpacity / 100f

    val permission = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        if (granted) {
            denied = false
            cameraActive = true
        } else {
            denied = true
            cameraActive = false
        }
    }

    // Ask for the camera the first time, when it isn't already allowed
    LaunchedEffect(Unit) {
        if (!denied && !context.cameraAllowed()) permission.launch(Manifest.permission.CAMERA)
    }

    // Coming back from Settings with access given
    LifecycleResumeEffect(Unit) {
        if (denied && context.cameraAllowed()) {
            denied = false
            cameraActive = true
        }
        onPauseOrDispose { }
    }

    val view = remember(context) {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
    }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }

    // CameraX normally keeps running while STARTED. Unbind on pause too, including a lock or rotation.
    // Only the use cases bound here are released, so another screen's camera is left alone.
    LifecycleResumeEffect(view, cameraActive) {
        if (!cameraActive) {
            return@LifecycleResumeEffect onPauseOrDispose { }
        }
        val main = ContextCompat.getMainExecutor(context)
        var active = true
        var release: (() -> Unit)? = null
        try {
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener({
                if (!active) return@addListener
                try {
                    val provider = future.get()
                    val selector = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
                        CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                    val preview = Preview.Builder().build().apply { setSurfaceProvider(view.surfaceProvider) }
                    val capture = ImageCapture.Builder().build()
                    val camera = provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                    val state = camera.cameraInfo.cameraState
                    val observer = Observer<CameraState> {
                        if (active && it.error != null) {
                            failed = true
                            cameraActive = false
                        }
                    }
                    imageCapture = capture
                    bound = true
                    failed = false
                    release = {
                        state.removeObserver(observer)
                        provider.unbind(preview, capture)
                        imageCapture = null
                        bound = false
                    }
                    state.observe(lifecycleOwner, observer)
                } catch (_: Exception) {
                    if (active) {
                        failed = true
                        cameraActive = false
                    }
                }
            }, main)
        } catch (_: RuntimeException) {
            failed = true
            cameraActive = false
        }
        onPauseOrDispose {
            active = false
            release?.invoke()
        }
    }

    fun takePhoto() {
        val capture = imageCapture ?: return
        if (busy || !bound) return
        busy = true
        saveFailed = false
        val file = try {
            app.photos.newCameraFile()
        } catch (_: IOException) {
            busy = false
            saveFailed = true
            return
        }
        val options = ImageCapture.OutputFileOptions.Builder(file).build()
        capture.takePicture(options, ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    app.photos.taken(file, target)
                    busy = false
                    currentClose()
                }

                override fun onError(exception: ImageCaptureException) {
                    app.photos.notTaken(file)
                    busy = false
                    saveFailed = true
                }
            })
    }

    fun retry() {
        saveFailed = false
        failed = false
        denied = false
        if (context.cameraAllowed()) cameraActive = true
        else permission.launch(Manifest.permission.CAMERA)
    }

    fun usePicker() {
        currentClose()
        currentPick()
    }

    Dialog(
        onDismissRequest = { if (!busy) currentClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = Color.Black) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                // The live picture with the faint earlier photo over it
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    AndroidView({ view }, Modifier.fillMaxSize())
                    if (ghostOn && selected != null && bound) {
                        Box(Modifier.fillMaxSize().alpha(fraction)) {
                            photos.Show(selected, name, Modifier.fillMaxSize(),
                                large = true, crop = false, shape = RectangleShape)
                        }
                    }
                    if (!bound && !denied && !failed) {
                        Text(
                            stringResource(R.string.ghost_camera_starting),
                            Modifier.align(Alignment.Center).padding(24.dp),
                            color = Color.White,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                    IconButton(
                        onClick = currentClose, enabled = !busy,
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_close),
                            stringResource(R.string.act_close), tint = Color.White)
                    }
                }

                // The controls under the picture, scrollable when the text is large
                val scroll = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                Column(
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).then(scroll)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (denied || failed) {
                        Text(
                            stringResource(
                                if (denied) R.string.ghost_camera_denied else R.string.ghost_camera_unavailable),
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = ::retry) {
                                Text(stringResource(R.string.ghost_camera_try_again))
                            }
                            OutlinedButton(onClick = ::usePicker) {
                                Text(stringResource(R.string.ghost_camera_use_picker))
                            }
                        }
                    } else {
                        if (choices.size > 1) {
                            Text(
                                stringResource(R.string.ghost_camera_earlier_photos),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(choices, key = { it.id }) { choice ->
                                    val current = choice.id == selectedId
                                    val day = choice.takenAt?.toLocalDateTime(zone)?.date?.toString() ?: ""
                                    val label = stringResource(R.string.ghost_camera_earlier_photo, day)
                                    Box(
                                        Modifier.size(56.dp)
                                            .clip(MaterialTheme.shapes.small)
                                            .then(
                                                if (current) Modifier.border(
                                                    2.dp, MaterialTheme.colorScheme.primary,
                                                    MaterialTheme.shapes.small)
                                                else Modifier
                                            )
                                            .semantics {
                                                if (current) stateDescription =
                                                    context.getString(R.string.ghost_camera_selected)
                                            }
                                            .clickable(
                                                onClickLabel = label,
                                                role = Role.Button,
                                                onClick = { selectedId = choice.id },
                                            ),
                                    ) {
                                        photos.Show(choice, name, Modifier.fillMaxSize(), large = false)
                                    }
                                }
                            }
                        }

                        if (choices.isNotEmpty()) {
                            Column(Modifier.fillMaxWidth()) {
                                OutlinedButton(
                                    onClick = { ghostOn = !ghostOn },
                                    modifier = Modifier.semantics {
                                        stateDescription = context.getString(
                                            if (ghostOn) R.string.ghost_camera_on else R.string.ghost_camera_off)
                                    },
                                ) {
                                    Text(stringResource(R.string.ghost_camera_ghost))
                                }
                                Slider(
                                    value = slideOpacity.toFloat(),
                                    onValueChange = { slideOpacity = it.toInt().coerceIn(10, 70) },
                                    onValueChangeFinished = { currentSaveOpacity(slideOpacity) },
                                    valueRange = 10f..70f,
                                    steps = 11,
                                    enabled = ghostOn,
                                    modifier = Modifier.fillMaxWidth().semantics {
                                        contentDescription = context.getString(R.string.ghost_camera_ghost_strength)
                                    },
                                )
                            }
                        }

                        if (saveFailed) {
                            Text(
                                stringResource(R.string.ghost_camera_save_failed),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }

                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier.size(72.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (bound && !busy) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.surfaceVariant,
                                        CircleShape,
                                    )
                                    .clickable(
                                        enabled = bound && !busy,
                                        onClickLabel = context.getString(R.string.ghost_camera_shutter),
                                        role = Role.Button,
                                        onClick = ::takePhoto,
                                    )
                                    .padding(8.dp),
                            ) {
                                Box(
                                    Modifier.fillMaxSize()
                                        .clip(CircleShape)
                                        .background(Color.White, CircleShape),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
