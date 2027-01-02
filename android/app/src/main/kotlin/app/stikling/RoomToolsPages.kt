package app.stikling

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.stikling.plantform.KeepPage
import app.stikling.plants.OpenPages
import app.stikling.rooms.RoomsScreen
import kotlinx.serialization.Serializable

/** Shelf photos opened from More, with no place filter. */
@Serializable
internal data object ShelfPhotosDestination : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        val app = LocalContext.current.applicationContext as StiklingApplication
        var pages by rememberSaveable { mutableStateOf(listOf("shelf:")) }
        // The last page keeps its place in the list, so it goes back only once
        OpenPages(app, collection, pages, LocalMenuLabel.current) { if (it.isEmpty()) back() else pages = it }
    }
}

/** Rooms from More. The pages its rows open go on top of it, and back from them finds the room as it was left. */
@Composable
internal fun RoomsWithPages(collection: CollectionView, back: () -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    var pages by rememberSaveable(collection.space.id) { mutableStateOf(emptyList<String>()) }
    val holder = rememberSaveableStateHolder()
    if (pages.isEmpty()) holder.KeepPage("rooms") { RoomsScreen(collection, onBack = back, backLabel = LocalMenuLabel.current, openPage = { pages = listOf(it) }) }
    else OpenPages(app, collection, pages, R.string.rooms_title) { pages = it }
}
