package app.stikling

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.stikling.plants.OpenPages
import kotlinx.serialization.Serializable

/** The ordinary records stack keeps the cross book, any plant it opens, and the way back together. */
@Serializable
internal data object CrossBookPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        val app = LocalContext.current.applicationContext as StiklingApplication
        var pages by rememberSaveable(active.space.id, active.personId) { mutableStateOf(listOf("breeding:crosses")) }
        OpenPages(app, collection, pages, LocalMenuLabel.current) { next ->
            if (next.isEmpty()) back() else pages = next
        }
    }
}
