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

/** A page opened from More, with what is opened from it on top. */
@Composable
private fun PagesFrom(first: String, context: MorePageContext) = with(context) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    var pages by rememberSaveable(active.space.id, active.personId) { mutableStateOf(listOf(first)) }
    OpenPages(app, collection, pages, R.string.more, CollectionLists(showPlants, showPropagations)) { next -> if (next.isEmpty()) back() else pages = next }
}
