package app.stikling

import androidx.compose.runtime.Composable
import app.stikling.removed.RemovedScreen
import kotlinx.serialization.Serializable

@Serializable
internal data object RecentlyRemovedPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        RemovedScreen(collection, if (previous == MoreDestination.Settings) R.string.settings else LocalMenuLabel.current, back)
    }
}
