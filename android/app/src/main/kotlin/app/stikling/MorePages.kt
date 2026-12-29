package app.stikling

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import app.stikling.away.AwayScreen
import app.stikling.careintervals.CareIntervalsScreen
import app.stikling.orders.OrdersScreen
import app.stikling.ownkinds.KindsOfCareScreen
import app.stikling.ownkinds.MeasurementKindsScreen
import app.stikling.pots.PotsScreen
import app.stikling.removed.RemovedScreen
import app.stikling.rooms.RoomsScreen
import app.stikling.sellers.SellersScreen
import app.stikling.supplies.SuppliesScreen
import app.stikling.tags.TagsScreen
import app.stikling.wishes.WishlistScreen
import kotlinx.serialization.Serializable

internal enum class MoreGroup(@StringRes val heading: Int) {
    Care(R.string.more_care),
    Collection(R.string.more_collection),
    Rooms(R.string.rooms_title),
    Supplies(R.string.supplies_supplies_back_to_supplies),
    LookUp(R.string.more_look_up),
    Settings(R.string.settings),
}

internal data class MoreEntry(
    val group: MoreGroup,
    @StringRes val title: Int,
    val page: MoreDestination.CollectionPage,
    val editorOnly: Boolean = false,
)

internal val moreEntries = listOf(
    MoreEntry(MoreGroup.Care, R.string.away_title, MoreDestination.Away()),
    MoreEntry(MoreGroup.Collection, R.string.wishes_wishlist_title, MoreDestination.Wishlist),
    MoreEntry(MoreGroup.Collection, R.string.plant_form_tags, MoreDestination.Tags, editorOnly = true),
    MoreEntry(MoreGroup.Collection, R.string.recently_removed_removed_title, MoreDestination.Removed, editorOnly = true),
    MoreEntry(MoreGroup.Rooms, R.string.rooms_title, MoreDestination.Rooms),
    MoreEntry(MoreGroup.Supplies, R.string.more_all_supplies, MoreDestination.Supplies),
    MoreEntry(MoreGroup.Supplies, R.string.orders_list_title, MoreDestination.Orders),
    MoreEntry(MoreGroup.Supplies, R.string.promises_sellers_supplies_sellers_title, MoreDestination.Sellers),
    MoreEntry(MoreGroup.Supplies, R.string.pots_title, MoreDestination.Pots, editorOnly = true),
    MoreEntry(MoreGroup.Settings, R.string.own_kinds_care_title, MoreDestination.CareKinds, editorOnly = true),
    MoreEntry(MoreGroup.Settings, R.string.ci_title, MoreDestination.CareIntervals),
    MoreEntry(MoreGroup.Settings, R.string.own_kinds_measure_title, MoreDestination.MeasureKinds, editorOnly = true),
)

internal class MorePageContext(
    val collection: CollectionView,
    val active: ActiveRecords,
    val back: () -> Unit,
    val open: (MoreDestination) -> Unit,
    val previous: MoreDestination?,
    val awayNavId: Int,
)

// The nested names are also the type names in stacks saved by earlier versions.
@Serializable
internal sealed interface MoreDestination {
    @Serializable data object Settings : MoreDestination
    @Serializable data object Backup : MoreDestination
    @Serializable data object Migration : MoreDestination
    @Serializable data object Report : MoreDestination

    @Serializable
    sealed interface CollectionPage : MoreDestination {
        @Composable fun Content(context: MorePageContext)
    }

    @Serializable data class Away(val fromToday: Boolean = false, val editId: String? = null) : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            AwayScreen(collection, onBack = back, openEditId = editId, openedFromToday = fromToday, navId = awayNavId)
        }
    }

    @Serializable data object Wishlist : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            WishlistScreen(collection, onBack = back)
        }
    }

    @Serializable data object Tags : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            RecordsPage(active) { TagsScreen(collection, active, onBack = back) }
        }
    }

    @Serializable data object Removed : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            RemovedScreen(collection, back)
        }
    }

    @Serializable data object Rooms : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            RoomsScreen(collection, onBack = back)
        }
    }

    @Serializable data object Supplies : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            SuppliesScreen(collection, onBack = back, onOpenSellers = { open(Sellers) })
        }
    }

    @Serializable data object Orders : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            OrdersScreen(collection, active, onBack = back)
        }
    }

    @Serializable data object Sellers : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            SellersScreen(collection, onBack = back, fromSupplies = previous == Supplies)
        }
    }

    @Serializable data object Pots : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            PotsScreen(collection, onBack = back)
        }
    }

    @Serializable data object CareKinds : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            KindsOfCareScreen(collection, onBack = back)
        }
    }

    @Serializable data object CareIntervals : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            CareIntervalsScreen(collection, active, onBack = back)
        }
    }

    @Serializable data object MeasureKinds : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            MeasurementKindsScreen(collection, onBack = back)
        }
    }
}
