package app.stikling

import androidx.compose.runtime.Composable
import app.stikling.ownfields.OwnFieldsScreen
import kotlinx.serialization.Serializable

@Serializable
internal data object OwnFieldsDestination : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        OwnFieldsScreen(collection, onBack = back)
    }
}
