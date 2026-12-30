package app.stikling

import androidx.compose.runtime.Composable
import app.stikling.quickadd.QuickAddScreen
import kotlinx.serialization.Serializable

@Serializable
internal data object QuickAddPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        QuickAddScreen(collection, LocalMenuLabel.current, back) {
            back()
            showPlants()
        }
    }
}
