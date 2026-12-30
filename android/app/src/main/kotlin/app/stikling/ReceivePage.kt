package app.stikling

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import app.stikling.plants.OpenPages
import app.stikling.receiving.ReceiveScreen
import kotlinx.serialization.Serializable

@Serializable
internal data class ReceivePage(val token: String? = null, val unreadLink: String? = null) : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) {
        val app = LocalContext.current.applicationContext as StiklingApplication
        var pages by rememberSaveable { mutableStateOf(emptyList<String>()) }
        if (pages.isEmpty()) ReceiveScreen(app, context.active, token, context.back, unreadLink = unreadLink) { pages = listOf(it) }
        else OpenPages(app, context.collection, pages, LocalMenuLabel.current) {
            if (it.isEmpty()) context.back() else pages = it
        }
    }
}
