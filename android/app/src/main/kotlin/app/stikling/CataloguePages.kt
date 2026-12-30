package app.stikling

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import app.stikling.catalogue.FeedsScreen
import app.stikling.catalogue.ProductsScreen
import app.stikling.catalogue.RecipesScreen
import app.stikling.catalogue.SoilScreen
import app.stikling.plantform.KeepPage
import kotlinx.serialization.Serializable

@Serializable
internal data class CataloguePageDestination(val page: CatalogueDestination) : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        page.Open(collection, LocalMenuLabel.current, null, back)
    }
}

@Serializable
internal enum class CatalogueDestination {
    Soil, Products, Feeds, Recipes;

    /** From More, Supplies, a use-by row, or an open form. Back always names that caller. */
    @Composable fun Open(view: CollectionView, parent: Int, shownId: String?, back: () -> Unit) {
        when (this) {
            Soil -> SoilScreen(view, back, parent, shownId)
            Products -> ProductsScreen(view, parent, shownId, back)
            Recipes -> RecipesScreen(view, parent, shownId, back)
            Feeds -> {
                var products by rememberSaveable(view.space.id) { mutableStateOf(false) }
                val holder = rememberSaveableStateHolder()
                if (products) {
                    ProductsScreen(view, R.string.feeds_feeds_title, back = { products = false })
                } else holder.KeepPage("feeds") {
                    FeedsScreen(view, back, { products = true }, parent, shownId)
                }
            }
        }
    }
}
