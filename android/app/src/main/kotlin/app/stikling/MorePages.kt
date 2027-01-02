package app.stikling

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import app.stikling.away.AwayScreen
import app.stikling.careintervals.CareIntervalsScreen
import app.stikling.orders.OrdersScreen
import app.stikling.ownkinds.KindsOfCareScreen
import app.stikling.ownkinds.MeasurementKindsScreen
import app.stikling.pots.PotsScreen
import app.stikling.removed.RemovedScreen
import app.stikling.sitter.SitterSheet
import app.stikling.sellers.SellersScreen
import app.stikling.stocktake.StocktakeScreen
import app.stikling.supplies.SuppliesScreen
import app.stikling.tidy.TidyScreen
import app.stikling.treatments.TreatmentRoute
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
    val editorOnly: Boolean = false,
    val logOnly: Boolean = false,
    val page: (() -> MoreDestination)? = null,
) {
    constructor(group: MoreGroup, @StringRes title: Int, page: MoreDestination, editorOnly: Boolean = false) :
        this(group, title, editorOnly, page = { page })

    fun isFor(active: ActiveRecords?) = (!editorOnly || active?.canEdit == true) && (!logOnly || active?.canLog == true)

    /** Like [isFor], for a link in a text. While no collection is open, only the pages that need none have one. */
    fun canOpen(active: ActiveRecords?) = isFor(active) &&
        (active != null || page?.invoke().let { it is MoreDestination.ReadingPage || it == MoreDestination.Settings })
}

internal val moreEntries = listOf(
    MoreEntry(MoreGroup.Care, R.string.wp_water_title, logOnly = true) { WaterHelpPage },
    MoreEntry(MoreGroup.Care, R.string.week_flowering_week_title, logOnly = true) { WeekPage(kotlin.uuid.Uuid.random().toString()) },
    MoreEntry(MoreGroup.Care, R.string.round_one, logOnly = true),
    MoreEntry(MoreGroup.Care, R.string.round_going_round, logOnly = true),
    MoreEntry(MoreGroup.Care, R.string.problems_pests_title),
    MoreEntry(MoreGroup.Care, R.string.treatment_plans_plans_title, MoreDestination.TreatmentPlans),
    MoreEntry(MoreGroup.Care, R.string.feeds_treat_recipes_link, CataloguePageDestination(CatalogueDestination.Recipes)),
    MoreEntry(MoreGroup.Care, R.string.away_title, MoreDestination.Away(), editorOnly = true),
    MoreEntry(MoreGroup.Care, R.string.sitter_sheet_away_sitter_sheet, MoreDestination.Sitter, editorOnly = true),
    MoreEntry(MoreGroup.Collection, R.string.wishes_wishlist_title, MoreDestination.Wishlist),
    MoreEntry(MoreGroup.Collection, R.string.offer_swaptitle, SwapPage),
    MoreEntry(MoreGroup.Collection, R.string.more_propagation_results, PropagationResultsDestination),
    MoreEntry(MoreGroup.Collection, R.string.breeding_nav_book, CrossBookPage),
    MoreEntry(MoreGroup.Collection, R.string.all_photos_title, AllPhotosPage),
    MoreEntry(MoreGroup.Collection, R.string.photos_title),
    MoreEntry(MoreGroup.Collection, R.string.receive_title, ReceivePage()),
    MoreEntry(MoreGroup.Collection, R.string.labels_title, LabelsMenuPage),
    MoreEntry(MoreGroup.Collection, R.string.scan_title, ScanLabelPage),
    MoreEntry(MoreGroup.Collection, R.string.prop_tl_kind_flowering, FloweringPage),
    MoreEntry(MoreGroup.Collection, R.string.collection_title, YourCollectionPage),
    MoreEntry(MoreGroup.Collection, R.string.catalogueprint_heading, CataloguePrintPage),
    MoreEntry(MoreGroup.Collection, R.string.quick_title, QuickAddPage, editorOnly = true),
    MoreEntry(MoreGroup.Collection, R.string.today_stocktake, MoreDestination.Stocktake, editorOnly = true),
    MoreEntry(MoreGroup.Collection, R.string.more_year, YearDestination),
    MoreEntry(MoreGroup.Collection, R.string.plant_form_tags, TagsPage, editorOnly = true),
    MoreEntry(MoreGroup.Collection, R.string.recently_removed_removed_title, RecentlyRemovedPage, editorOnly = true),
    MoreEntry(MoreGroup.Collection, R.string.r7_transfer_compare_entrylink, CompareWithFriendPage),
    MoreEntry(MoreGroup.Rooms, R.string.rooms_title, MoreDestination.Rooms),
    MoreEntry(MoreGroup.Rooms, R.string.map_home_title, HomeMapDestination),
    MoreEntry(MoreGroup.Rooms, R.string.shelf_photos_list_title, ShelfPhotosDestination),
    MoreEntry(MoreGroup.Rooms, R.string.r7_transfer_moving_rowtitle, MovingHomePage, editorOnly = true),
    MoreEntry(MoreGroup.Supplies, R.string.more_all_supplies, MoreDestination.Supplies),
    MoreEntry(MoreGroup.Supplies, R.string.supplies_stock_shopping_page_title, MoreDestination.ShoppingList),
    MoreEntry(MoreGroup.Supplies, R.string.supplies_stock_shopping_stock_link, MoreDestination.Stock),
    MoreEntry(MoreGroup.Supplies, R.string.orders_list_title, MoreDestination.Orders),
    MoreEntry(MoreGroup.Supplies, R.string.promises_sellers_supplies_sellers_title, MoreDestination.Sellers),
    MoreEntry(MoreGroup.Supplies, R.string.money_title, MoneyDestination),
    MoreEntry(MoreGroup.Supplies, R.string.pots_title, MoreDestination.Pots, editorOnly = true),
    MoreEntry(MoreGroup.Supplies, R.string.soil_mixes_mixes_title, CataloguePageDestination(CatalogueDestination.Soil), editorOnly = true),
    MoreEntry(MoreGroup.Supplies, R.string.feeds_products_title, CataloguePageDestination(CatalogueDestination.Products), editorOnly = true),
    MoreEntry(MoreGroup.Supplies, R.string.feeds_feeds_title, CataloguePageDestination(CatalogueDestination.Feeds)),
    MoreEntry(MoreGroup.LookUp, R.string.dictionary_title, PlantDictionaryPage),
    MoreEntry(MoreGroup.LookUp, R.string.plant_names_title, PlantNamesPage),
    MoreEntry(MoreGroup.LookUp, R.string.guides_help_guides, GuidesPage),
    MoreEntry(MoreGroup.LookUp, R.string.guides_help_help, HelpPage),
    MoreEntry(MoreGroup.LookUp, R.string.guides_help_whats_new, WhatsNewPage),
    MoreEntry(MoreGroup.Settings, R.string.backup_title, MoreDestination.Backup),
    MoreEntry(MoreGroup.Settings, R.string.own_kinds_care_title, MoreDestination.CareKinds, editorOnly = true),
    MoreEntry(MoreGroup.Settings, R.string.ci_title, MoreDestination.CareIntervals, editorOnly = true),
    MoreEntry(MoreGroup.Settings, R.string.own_kinds_measure_title, MoreDestination.MeasureKinds, editorOnly = true),
    MoreEntry(MoreGroup.Settings, R.string.plant_form_fields, OwnFieldsDestination, editorOnly = true),
    MoreEntry(MoreGroup.Settings, R.string.publish_title, PublicDestination),
    MoreEntry(MoreGroup.Settings, R.string.tidy_up_title, MoreDestination.Tidy, editorOnly = true),
)

/**
 * What a back button says on a page that leaves for the More menu. A page opened from Help, What's new or a guide goes
 * back there instead, so there it only says Back.
 */
internal val LocalMenuLabel = compositionLocalOf { R.string.more }

internal class MorePageContext(
    val collection: CollectionView,
    val active: ActiveRecords,
    val back: () -> Unit,
    val open: (MoreDestination) -> Unit,
    val previous: MoreDestination?,
    val awayNavId: Int,
    val addPlant: () -> Unit,
    val addBatch: () -> Unit,
    /** Opens the list of plants without the filters and pages it was left with. */
    val showPlants: () -> Unit = {},
    val showPropagations: () -> Unit = {},
    val rootFromToday: Boolean = false,
)

// The nested names are also the type names in stacks saved by earlier versions.
@Serializable
internal sealed interface MoreDestination {
    @Serializable data object Settings : MoreDestination
    @Serializable data object People : MoreDestination
    @Serializable data object Backup : MoreDestination
    @Serializable data object Migration : MoreDestination
    @Serializable data object Report : MoreDestination

    @Serializable
    sealed interface CollectionPage : MoreDestination {
        @Composable fun Content(context: MorePageContext)
    }

    /** Text that comes with the app. It needs no collection, and stays open when another one is opened. */
    @Serializable
    sealed interface ReadingPage : MoreDestination {
        @Composable fun Content(context: ReadingContext)
    }

    @Serializable data object TreatmentPlans : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            TreatmentRoute(active, collection.revision, "plans", back)
        }
    }

    @Serializable data class Away(val fromToday: Boolean = false, val editId: String? = null) : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            AwayScreen(collection, onBack = back, openEditId = editId, openedFromToday = fromToday,
                navId = awayNavId, onSitter = { open(Sitter) }, returnToSheet = previous == Sitter && editId != null)
        }
    }

    @Serializable data object Sitter : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            SitterSheet(onNavigate = { route ->
                when {
                    route != "away" -> open(Away(editId = route.removePrefix("away/")))
                    previous is Away -> back()
                    else -> open(Away())
                }
            }, onBack = back, fromAway = previous is Away, fromToday = context.rootFromToday)
        }
    }

    @Serializable data object Stocktake : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            StocktakeScreen(collection, active, LocalMenuLabel.current, back = back)
        }
    }

    @Serializable data object Tidy : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            val parent = if (previous == Settings) R.string.settings else LocalMenuLabel.current
            TidyScreen(collection, parent, back) { view, returnToTidy ->
                RemovedScreen(view, R.string.tidy_up_title, returnToTidy)
            }
        }
    }

    @Serializable data object Wishlist : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            WishlistScreen(collection, onBack = back, backLabel = LocalMenuLabel.current)
        }
    }

    @Serializable data object Rooms : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            RoomsWithPages(collection, back)
        }
    }

    @Serializable data object Supplies : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            SuppliesScreen(collection, onBack = back)
        }
    }

    @Serializable data object ShoppingList : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            SuppliesScreen(collection, back, initialPage = "shopping", rootBackLabel = LocalMenuLabel.current)
        }
    }

    @Serializable data object Stock : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            SuppliesScreen(collection, back, initialPage = "stock", rootBackLabel = LocalMenuLabel.current)
        }
    }

    @Serializable data object Orders : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            OrdersScreen(collection, active, onBack = back, backLabel = LocalMenuLabel.current)
        }
    }

    @Serializable data object Sellers : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            SellersScreen(collection, onBack = back, fromSupplies = previous == Supplies)
        }
    }

    @Serializable data object Pots : CollectionPage {
        @Composable override fun Content(context: MorePageContext) = with(context) {
            PotsScreen(collection, onBack = back, backLabel = LocalMenuLabel.current)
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
