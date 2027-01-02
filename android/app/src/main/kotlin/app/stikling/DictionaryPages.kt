package app.stikling

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.stikling.dictionary.CollectionLists
import app.stikling.dictionary.dictionaryPath
import app.stikling.plants.OpenPages
import app.stikling.plants.allPhotosPage
import kotlinx.serialization.Serializable

@Serializable
internal data object PlantDictionaryPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = PagesFrom(dictionaryPath(), context)
}

@Serializable
internal data object YourCollectionPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = PagesFrom("collection:", context)
}

@Serializable
internal data object PlantNamesPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = PagesFrom("plant-names:", context)
}

@Serializable
internal data object CataloguePrintPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = PagesFrom("catalogue:", context)
}

@Serializable
internal data object SwapPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = PagesFrom("swap:", context)
}

/** All photos is opened from Plants. This is for the links to it in What's new. */
@Serializable
internal data object AllPhotosPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = PagesFrom(allPhotosPage(), context)
}

/** A page opened from More, with what is opened from it on top. */
@Composable
private fun PagesFrom(first: String, context: MorePageContext) = with(context) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    var pages by rememberSaveable(active.space.id, active.personId) { mutableStateOf(listOf(first)) }
    OpenPages(app, collection, pages, if (previous == MoreDestination.Settings) R.string.settings else LocalMenuLabel.current, CollectionLists(showPlants, showPropagations)) { next -> if (next.isEmpty()) back() else pages = next }
}
