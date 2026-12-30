package app.stikling.scan

import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors

/**
 * Frames are 640 x 480 unless a size is asked for, and the code on a small label needs more points than that. The
 * phone gives the closest size it can, first a smaller one.
 */
private val frameSize = ResolutionSelector.Builder()
    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
    .setResolutionStrategy(
        ResolutionStrategy(Size(1920, 1440), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
    .build()

@Composable
internal fun LabelCamera(onRead: (String) -> Unit, onFailure: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = remember(context) {
        PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
    }
    // On a phone on its side the picture leaves room for the button under it
    val widest = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.6f * SHAPE
    AndroidView({ view }, Modifier.widthIn(max = widest).fillMaxWidth().aspectRatio(SHAPE))
    val read by rememberUpdatedState(onRead)
    val fail by rememberUpdatedState(onFailure)

    // CameraX normally keeps running while STARTED. Unbind on pause too, including a lock or rotation.
    LifecycleResumeEffect(view) {
        val main = ContextCompat.getMainExecutor(context)
        val worker = Executors.newSingleThreadExecutor()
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
                    val frames = ImageAnalysis.Builder()
                        .setResolutionSelector(frameSize)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    val decoder = LabelDecoder()
                    val camera = provider.bindToLifecycle(lifecycleOwner, selector, preview, frames)
                    val state = camera.cameraInfo.cameraState
                    // CameraX tries again by itself after the others, such as another app having the camera
                    val earlier = state.value?.error
                    val observer = Observer<CameraState> {
                        val error = it.error
                        if (active && error != null && error !== earlier && error.type == CameraState.ErrorType.CRITICAL) fail()
                    }
                    release = {
                        state.removeObserver(observer)
                        frames.clearAnalyzer()
                        provider.unbind(preview, frames)
                    }
                    state.observe(lifecycleOwner, observer)
                    frames.setAnalyzer(worker) { frame ->
                        try {
                            val plane = frame.planes[0]
                            val bytes = ByteArray(plane.buffer.remaining())
                            plane.buffer.get(bytes)
                            val text = decoder.decode(bytes, frame.width, frame.height, plane.rowStride)
                            if (text != null) main.execute { if (active) read(text) }
                        } catch (_: RuntimeException) {
                            // One frame that can't be read says nothing about the next
                        } finally {
                            frame.close()
                        }
                    }
                } catch (_: Exception) {
                    fail()
                }
            }, main)
        } catch (_: RuntimeException) {
            fail()
        }
        onPauseOrDispose {
            active = false
            release?.invoke()
            worker.shutdown()
        }
    }
}

/** The width of the picture against its height. */
private const val SHAPE = 1.25f
