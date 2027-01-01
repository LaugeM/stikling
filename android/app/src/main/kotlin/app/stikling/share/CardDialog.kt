package app.stikling.share

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.stikling.ActiveRecords

/** Today opens just the local editor, with no route to a public page. */
@Composable
internal fun MemoryCardSheet(active: ActiveRecords, plant: String, start: CardPairStart, close: () -> Unit) {
    CardDialog(close) {
        CardScreen(active, plant, propagation = false, link = null, close = close, start = start)
    }
}

@Composable
internal fun CardDialog(close: () -> Unit, content: @Composable () -> Unit) {
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), content = content)
    }
}
