package app.stikling

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.stikling.maps.MapPageKind
import app.stikling.maps.MapPageRoute
import app.stikling.maps.MapParent
import app.stikling.plants.OpenPages
import kotlinx.serialization.Serializable

/** A direct More entry and a route from Rooms/Plants use the very same stack and saved page state. */
@Serializable
internal data object HomeMapDestination : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        val app = LocalContext.current.applicationContext as StiklingApplication
        var pages by rememberSaveable(collection.space.id) {
            mutableStateOf(listOf(MapPageRoute(MapPageKind.Home, MapParent(MapParent.Kind.More)).page()))
        }
        OpenPages(app, collection, pages, LocalMenuLabel.current) { if (it.isEmpty()) back() else pages = it }
    }
}
