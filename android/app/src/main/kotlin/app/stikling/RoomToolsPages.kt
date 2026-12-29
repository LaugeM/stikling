package app.stikling

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.stikling.plants.OpenPages
import kotlinx.serialization.Serializable

/** Shelf photos opened from More, with no place filter. */
@Serializable
internal data object ShelfPhotosDestination : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        val app = LocalContext.current.applicationContext as StiklingApplication
        var pages by rememberSaveable { mutableStateOf(listOf("shelf:")) }
        if (pages.isEmpty()) {
            SideEffect { back() }
        } else {
            OpenPages(app, collection, pages, R.string.more) { pages = it }
        }
    }
}

/** A row on a room's page opened from More, Rooms, like its readings or grow lights. */
@Serializable
internal data class RoomToolDestination(val page: String) : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        val app = LocalContext.current.applicationContext as StiklingApplication
        var pages by rememberSaveable { mutableStateOf(listOf(page)) }
        if (pages.isEmpty()) {
            SideEffect { back() }
        } else {
            OpenPages(app, collection, pages, R.string.rooms_title) { pages = it }
        }
    }
}
