package app.stikling

import androidx.compose.runtime.Composable
import app.stikling.tags.TagsScreen
import kotlinx.serialization.Serializable

@Serializable
internal data object TagsPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        TagsScreen(collection, active, onBack = back)
    }
}
