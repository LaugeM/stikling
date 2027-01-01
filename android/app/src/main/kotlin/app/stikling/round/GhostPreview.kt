package app.stikling.round

import android.content.Context
import android.view.Surface
import android.view.View
import androidx.camera.core.ImageCaptureException
import app.stikling.photos.PhotoTarget
import app.stikling.photos.Photos
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Only the hardware is replaced in camera route tests, never the inbox or save. */
internal fun interface RoundLens {
    fun take(context: Context, photos: Photos, target: PhotoTarget, saved: () -> Unit, failed: () -> Unit)
}

private class CameraXLens(private val capture: ImageCapture, private val front: Boolean) : RoundLens {
    override fun take(context: Context, photos: Photos, target: PhotoTarget, saved: () -> Unit, failed: () -> Unit) {
        try {
            val (receipt, file) = photos.prepareRoundShot(target)
            try {
                val metadata = ImageCapture.Metadata().apply { isReversedHorizontal = front }
                val output = ImageCapture.OutputFileOptions.Builder(file).setMetadata(metadata).build()
                capture.takePicture(output, ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                        photos.finishRoundShot(receipt, true)
                        saved()
                    }
                    override fun onError(exception: ImageCaptureException) {
                        photos.finishRoundShot(receipt, false)
                        failed()
                    }
                })
            } catch (e: RuntimeException) {
                photos.finishRoundShot(receipt, false)
                throw e
            }
        } catch (_: Exception) {
            failed()
        }
    }
}

/** A TextureView so the Compose overlay is drawn *over* the live pixels, never into ImageCapture's JPEG. */
@Composable
internal fun GhostPreview(modifier: Modifier, ready: (RoundLens?) -> Unit, failed: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
    }
    val onReady by rememberUpdatedState(ready)
    val onFailure by rememberUpdatedState(failed)
    AndroidView({ view }, modifier)
    LifecycleResumeEffect(view, owner) {
        var current = true
        var release: (() -> Unit)? = null
        view.doOnLayout {
            if (current) try {
                val future = ProcessCameraProvider.getInstance(context)
                future.addListener({
                    if (!current) return@addListener
                    try {
                        val provider = future.get()
                        val front = !provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                        val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                        val preview = Preview.Builder().build().apply { setSurfaceProvider(view.surfaceProvider) }
                        val capture = ImageCapture.Builder().setTargetRotation(view.display?.rotation ?: Surface.ROTATION_0).build()
                        val group = UseCaseGroup.Builder().addUseCase(preview).addUseCase(capture).apply {
                            view.viewPort?.let { setViewPort(it) }
                        }.build()
                        val camera = provider.bindToLifecycle(owner, selector, group)
                        val state = camera.cameraInfo.cameraState
                        val observer = Observer<CameraState> {
                            if (current) {
                                onReady(if (it.type == CameraState.Type.OPEN) CameraXLens(capture, front) else null)
                                if (it.error?.type == CameraState.ErrorType.CRITICAL) onFailure()
                            }
                        }
                        release = {
                            state.removeObserver(observer)
                            provider.unbind(preview, capture)
                        }
                        state.observe(owner, observer)
                    } catch (_: Exception) {
                        onFailure()
                    }
                }, ContextCompat.getMainExecutor(context))
            } catch (_: RuntimeException) {
                onFailure()
            }
        }
        onPauseOrDispose {
            current = false
            release?.invoke()
            onReady(null)
        }
    }
}
