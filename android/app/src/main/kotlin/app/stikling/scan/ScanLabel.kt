package app.stikling.scan

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.stikling.Announced
import app.stikling.CollectionView
import app.stikling.LocalMenuLabel
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.labels.ScanDecision
import app.stikling.photos.cameraAllowed
import app.stikling.problems.*
import kotlinx.coroutines.*

@Composable
internal fun ScanLabel(app: StiklingApplication, view: CollectionView, back: () -> Unit, open: (String) -> Unit) {
    val hasCamera = remember { app.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var running by rememberSaveable { mutableStateOf(false) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var photo by rememberSaveable { mutableStateOf<String?>(null) }
    var route by rememberSaveable { mutableStateOf<String?>(null) }
    var message by rememberSaveable { mutableIntStateOf(0) }
    val permission = rememberLauncherForActivityResult(RequestPermission()) { allowed ->
        denied = !allowed
        running = allowed
    }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri -> photo = uri?.toString() }

    // Coming back from Settings with access given
    LifecycleResumeEffect(Unit) {
        if (app.cameraAllowed()) denied = false
        onPauseOrDispose { }
    }

    fun accept(text: String?) {
        val path = text?.let(::labelPath)
        if (path == null) {
            message = if (text == null) R.string.scan_unreadable else R.string.scan_foreign
        } else {
            running = false
            message = 0
            route = path
        }
    }
    LaunchedEffect(photo) {
        val uri = photo ?: return@LaunchedEffect
        val text = try {
            withContext(Dispatchers.IO) { readPhoto(app.contentResolver, Uri.parse(uri)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        photo = null
        accept(text)
    }
    // A sync can bring a missing record in while the message is on screen.
    LaunchedEffect(route, view) {
        val path = route ?: return@LaunchedEffect
        val result = try {
            withContext(Dispatchers.IO) { findLabel(app.records.open(), view.space, path) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = R.string.scan_failed
            return@LaunchedEffect
        }
        when (result) {
            is LabelResult.Open -> {
                // Cleared first, so coming back from the page does not open it again.
                route = null
                open(result.page)
            }
            LabelResult.Missing -> message = R.string.scan_missing
            LabelResult.Removed -> message = R.string.scan_removed
        }
    }
    LaunchedEffect(running, message) {
        if (running && message == R.string.scan_foreign) {
            delay(ScanDecision.noticeMillis.toLong())
            message = 0
        }
    }
    val busy = photo != null || (route != null && message == 0)
    Page {
        BackButton(stringResource(LocalMenuLabel.current), back)
        Title(stringResource(R.string.scan_title))
        Muted(stringResource(R.string.scan_intro))
        if (running && LocalWindowInfo.current.isWindowFocused) {
            if (app.cameraAllowed()) {
                LabelCamera(
                    onRead = { if (running) accept(it) },
                    onFailure = {
                        if (running) {
                            running = false
                            message = R.string.scan_camera_failed
                        }
                    },
                )
            } else LaunchedEffect(Unit) {
                running = false
                denied = true
            }
        }
        Announced {
            when {
                busy -> Text(stringResource(R.string.scan_reading))
                message != 0 -> Text(stringResource(message))
                denied -> Text(stringResource(R.string.scan_denied))
                !hasCamera -> Text(stringResource(R.string.scan_missing_camera))
            }
        }
        if (hasCamera) {
            PrimaryButton(stringResource(if (running) R.string.scan_stop else R.string.scan_start), !busy, {
                route = null
                message = 0
                denied = false
                if (running) running = false
                else if (app.cameraAllowed()) running = true
                else permission.launch(Manifest.permission.CAMERA)
            })
        }
        if (denied) {
            val settings = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            TextButton({
                try {
                    app.startActivity(settings)
                } catch (_: ActivityNotFoundException) {
                    message = R.string.scan_camera_failed
                }
            }) { Text(stringResource(R.string.scan_settings)) }
        }
        TextButton({
            running = false
            route = null
            message = 0
            denied = false
            try {
                picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
            } catch (_: ActivityNotFoundException) {
                message = R.string.photos_no_app
            }
        }, enabled = !busy) { Text(stringResource(R.string.scan_photo)) }
    }
}
