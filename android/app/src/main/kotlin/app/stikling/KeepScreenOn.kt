package app.stikling

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalView

internal val LocalKeepScreenOn = compositionLocalOf { true }

@Composable
internal fun KeepScreenOn() {
    if (!LocalKeepScreenOn.current) return
    val view = LocalView.current
    DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
}
