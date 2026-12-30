package app.stikling

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import app.stikling.plants.OpenPages
import app.stikling.scan.ScanLabel
import kotlinx.serialization.Serializable

@Serializable
internal data object ScanLabelPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) {
        val app = LocalContext.current.applicationContext as StiklingApplication
        var pages by rememberSaveable { mutableStateOf(emptyList<String>()) }
        if (pages.isEmpty()) ScanLabel(app, context.collection, context.back) { pages = listOf(it) }
        else OpenPages(app, context.collection, pages, LocalMenuLabel.current) {
            if (it.isEmpty()) context.back() else pages = it
        }
    }
}
