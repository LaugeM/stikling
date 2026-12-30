package app.stikling.scan

import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors

@Composable
internal fun LabelCamera(onRead: (String) -> Unit, onFailure: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = remember(context) {
        PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
    }
    AndroidView({ view }, Modifier.fillMaxWidth().aspectRatio(1.25f))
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
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    val decoder = LabelDecoder()
                    val camera = provider.bindToLifecycle(lifecycleOwner, selector, preview, frames)
                    val state = camera.cameraInfo.cameraState
                    val observer = Observer<CameraState> { if (active && it.error != null) fail() }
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
                            main.execute { if (active) fail() }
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
