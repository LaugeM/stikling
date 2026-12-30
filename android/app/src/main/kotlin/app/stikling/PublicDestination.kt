package app.stikling

import androidx.compose.runtime.Composable
import app.stikling.sharing.SharingScreen
import kotlinx.serialization.Serializable

@Serializable
internal data object PublicDestination : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = SharingScreen(context.active, context.back)
}
