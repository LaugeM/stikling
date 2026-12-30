package app.stikling

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import app.stikling.plants.OpenPages
import app.stikling.watering.waterPage
import kotlinx.serialization.Serializable

/** The Help link opens the same pass as Plants, on a stack that returns to the answer. */
@Serializable
internal data object WaterHelpPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        val app = LocalContext.current.applicationContext as StiklingApplication
        var pages by rememberSaveable(collection.space.id) { mutableStateOf(listOf(waterPage())) }
        OpenPages(app, collection, pages, LocalMenuLabel.current) { if (it.isEmpty()) back() else pages = it }
    }
}
