package app.stikling.supplies

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.Announced
import app.stikling.CatalogueDestination
import app.stikling.CollectionView
import app.stikling.numbers.NumbersMoneyScreen
import app.stikling.orders.OrdersScreen
import app.stikling.pots.PotsScreen
import app.stikling.sellers.SellersScreen
import app.stikling.plantform.KeepPage
import app.stikling.LocalMenuLabel
import app.stikling.problems.BackButton
import app.stikling.problems.Title
import app.stikling.Loading
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.stock.DueKind
import app.stikling.core.stock.DueStock
import app.stikling.core.stock.SuppliesPageData
import app.stikling.core.stock.forCurrentAccess
import app.stikling.core.storage.RecordSpace
import app.stikling.plantform.FormPlace
import app.stikling.plantform.GuardFormPlace
import app.stikling.plants.Retry
import app.stikling.rememberKeptGridState
import app.stikling.rooms.Hint
import app.stikling.rooms.Message
import app.stikling.rooms.SectionLabel

private const val SHOPPING = "shopping"
private const val STOCK = "stock"

internal fun suppliesViewModelKey(space: RecordSpace) = "supplies|${space.owner.name}|${space.id}"

/** The supplies under More, and the pages opened from there. */
@Composable
internal fun SuppliesScreen(collection: CollectionView, onBack: () -> Unit) {
    SuppliesScreen(collection, onBack, initialPage = null, rootBackLabel = LocalMenuLabel.current)
}

/** The stock and shopping links in spending open a specific page instead of the overview. */
@Composable
internal fun SuppliesScreen(collection: CollectionView, onBack: () -> Unit, initialPage: String?, rootBackLabel: Int) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val resources = LocalResources.current
    val language = stringResource(R.string.today_language)
    val text = remember(resources, language) { StockText(resources, language) }
    val model: SuppliesViewModel = viewModel(
        key = suppliesViewModelKey(collection.space),
        factory = SuppliesViewModel.Factory,
    )
    // The open pages, the last one shown. Empty is the overview. The stock can have a supply to show after a colon.
    var pages by rememberSaveable(collection.space.id, initialPage) { mutableStateOf(emptyList<String>()) }
    val open = pages.lastOrNull() ?: initialPage
    val page = when (open?.substringBefore(':')) {
        SHOPPING -> SuppliesPage.Shopping
        STOCK -> SuppliesPage.Stock
        else -> SuppliesPage.Overview
    }
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val active = sync.active?.takeIf { it.space == collection.space }
    val related = open?.substringBefore(':')?.takeUnless { it == SHOPPING || it == STOCK }
    val load = { model.load(collection, page, language, text.mixing, text.pests) }
    // Also when the app comes to the front again, since "Bought today" and the use by texts go by the day
    LifecycleStartEffect(collection, active, page, language, related) {
        if (related == null) load()
        onStopOrDispose {}
    }

    GuardFormPlace(FormPlace.More)
    val holder = rememberSaveableStateHolder()
    fun go(to: String) {
        model.clearProblem()
        pages = pages + to
    }
    val back = {
        model.clearProblem()
        if (pages.isEmpty()) onBack()
        else {
            // A page that is left starts over the next time, and the one under it is as it was
            holder.removeState(pages.size)
            pages = pages.dropLast(1)
        }
    }
    BackHandler(onBack = back)

    val read = model.data(collection.space)
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Announced {
            model.said?.let { said -> Spacer(Modifier.size(1.dp).semantics { contentDescription = said }) }
        }
        holder.KeepPage(pages.size) {
            val canEdit = active?.canEdit == true
            val stock = read?.stock?.forCurrentAccess(canEdit)
            val shopping = read?.shopping?.forCurrentAccess(canEdit)
            val parent = if (pages.isEmpty()) rootBackLabel else when ((pages.dropLast(1).lastOrNull() ?: initialPage)?.substringBefore(':')) {
                STOCK -> R.string.supplies_stock_shopping_stock_link
                SHOPPING -> R.string.supplies_stock_shopping_page_title
                else -> R.string.supplies_supplies_back_to_supplies
            }
            val showId = open?.substringAfter(':', "")?.ifEmpty { null }
            when {
                // Pots guards its own open draft. A change of role is not a request to pop this page.
                related == "pots" -> PotsScreen(collection, onBack = back, backLabel = parent)
                related != null && active == null -> Loading()
                related in setOf("soil-mixes", "products") && active?.canEdit != true ->
                    LaunchedEffect(related, active) { back() }
                related == "orders" -> OrdersScreen(collection, checkNotNull(active), back, parent)
                related == "sellers" -> SellersScreen(collection, onBack = back, fromSupplies = true)
                related == "money" -> NumbersMoneyScreen(collection, onBack = back, onSupplies = back)
                related == "soil-mixes" -> CatalogueDestination.Soil.Open(collection, parent, null, back)
                related == "products" -> CatalogueDestination.Products.Open(collection, parent, null, back)
                related == "feeds" -> CatalogueDestination.Feeds.Open(collection, parent, showId, back)
                related == "treatment-recipes" -> CatalogueDestination.Recipes.Open(collection, parent, showId, back)
                page == SuppliesPage.Stock && stock != null ->
                    StockPage(model, stock, text, back, show = showId, backLabel = parent, openPots = { go("pots") }) { go(SHOPPING) }
                page == SuppliesPage.Shopping && shopping != null -> ShoppingPage(model, shopping, text, back, backLabel = parent) { go(STOCK) }
                else -> Overview(collection.space.id, model, read?.overview.takeIf { page == SuppliesPage.Overview }, page, text, back, load, ::go, canEdit, backLabel = parent)
            }
        }
    }
}

@Composable
private fun Overview(
    collection: String, model: SuppliesViewModel, data: SuppliesPageData?, page: SuppliesPage, text: StockText, back: () -> Unit, retry: () -> Unit, open: (String) -> Unit,
    canEdit: Boolean, backLabel: Int,
) {
    val title = when (page) {
        SuppliesPage.Overview -> R.string.supplies_supplies_back_to_supplies
        SuppliesPage.Stock -> R.string.supplies_stock_shopping_stock_link
        SuppliesPage.Shopping -> R.string.supplies_stock_shopping_page_title
    }
    val list = rememberKeptGridState(collection, ready = data != null)
    PageGrid(title, back, list, backLabel) {
        when {
            data != null -> {
                wide { Hint(stringResource(R.string.supplies_supplies_supplies_intro)) }
                if (data.due.isNotEmpty()) {
                    wide { SectionLabel(stringResource(R.string.supplies_supplies_use_up_soon_heading, data.due.size)) }
                    for (line in data.due) item(key = "due:${line.kind}:${line.id}") {
                        val dest = when (line.kind) {
                            DueKind.Supply -> STOCK
                            DueKind.Feed -> "feeds"
                            DueKind.Recipe -> "treatment-recipes"
                        }
                        DueRow(line, text.due(line, model.today())) { open("$dest:${line.id}") }
                    }
                }
                // The groups of the web, with a row for each page the app has
                wide { SectionLabel(stringResource(R.string.supplies_supplies_supplies_group_shopping)) }
                item {
                    SuppliesRow(R.drawable.ic_checklist, R.string.supplies_stock_shopping_page_title, text.shoppingRow(data.stock)) { open(SHOPPING) }
                }
                item { SuppliesRow(R.drawable.ic_box, R.string.supplies_stock_shopping_stock_link, text.stockRow(data.stock)) { open(STOCK) } }
                item {
                    val detail = if (data.ordersOnWay == 0) stringResource(R.string.supplies_orders_supplies_orders_none)
                        else stringResource(R.string.supplies_orders_supplies_orders_on_the_way, data.ordersOnWay)
                    SuppliesRow(R.drawable.ic_parcel, R.string.orders_list_title, detail) { open("orders") }
                }
                item {
                    val sellers = data.sellers
                    val detail = if (sellers == 0) stringResource(R.string.promises_sellers_supplies_supplies_sellers_none)
                        else pluralStringResource(R.plurals.promises_sellers_supplies_supplies_seller, sellers, sellers)
                    SuppliesRow(R.drawable.ic_tag, R.string.promises_sellers_supplies_supplies_sellers, detail) { open("sellers") }
                }
                item { SuppliesRow(R.drawable.ic_box, R.string.money_title, stringResource(R.string.catalog_nav_money)) { open("money") } }
                wide { SectionLabel(stringResource(R.string.supplies_supplies_supplies_group_potting)) }
                if (canEdit) {
                    item {
                        val parts = mutableListOf<String>()
                        if (data.plainTypes > 0) parts += stringResource(R.string.supplies_supplies_pots_free,
                            pluralStringResource(R.plurals.supplies_supplies_pot, data.potsHere, data.potsHere), data.potsFree)
                        if (data.containers > 0) parts += pluralStringResource(R.plurals.supplies_supplies_container, data.containers, data.containers)
                        SuppliesRow(R.drawable.ic_pot, R.string.pots_title, parts.joinToString(", ").ifEmpty { stringResource(R.string.supplies_supplies_pots_none) }) { open("pots") }
                    }
                    item {
                        val count = catalogueCount(data.mixes, R.plurals.catalog_nav_mix, R.string.catalog_nav_mixes_none)
                        val detail = if (data.retired > 0) stringResource(R.string.catalog_nav_retired, count, data.retired) else count
                        SuppliesRow(R.drawable.ic_care_repot, R.string.soil_mixes_mixes_title, detail) { open("soil-mixes") }
                    }
                    item { SuppliesRow(R.drawable.ic_box, R.string.feeds_products_title,
                        catalogueCount(data.products, R.plurals.catalog_nav_product, R.string.catalog_nav_products_none)) { open("products") } }
                }
                item { SuppliesRow(R.drawable.ic_care_feed, R.string.feeds_feeds_title,
                    catalogueCount(data.feeds, R.plurals.catalog_nav_feed, R.string.catalog_nav_feeds_none)) { open("feeds") } }
                item { SuppliesRow(R.drawable.ic_pest, R.string.feeds_treat_recipes_link,
                    catalogueCount(data.recipes, R.plurals.catalog_nav_recipe, R.string.catalog_nav_recipes_none)) { open("treatment-recipes") } }
            }
            model.failed -> wide { Retry(R.string.supplies_failed, retry) }
            else -> wide { Loading(Modifier.padding(32.dp)) }
        }
    }
}

@Composable private fun catalogueCount(count: Int, plural: Int, empty: Int): String =
    if (count == 0) stringResource(empty) else pluralStringResource(plural, count, count)

/** A row that opens a page, with what is on it. */
@Composable
private fun SuppliesRow(icon: Int, title: Int, detail: String, open: () -> Unit) {
    Surface(open, Modifier.fillMaxWidth().semantics { role = Role.Button }, shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(painterResource(icon), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(painterResource(R.drawable.ic_chevron_right), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Something to use up soon. Red is only for a day that has passed. */
@Composable
private fun DueRow(line: DueStock, says: String, open: (() -> Unit)?) {
    FlowRow(
        (if (open == null) Modifier.semantics(mergeDescendants = true) {} else Modifier.clickable(role = Role.Button, onClick = open))
            .fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(line.name, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.titleMedium)
        Text(says, style = MaterialTheme.typography.bodyMedium,
            color = if (line.isPast) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The frame of the supply pages: the way back, the title, and as many columns as there is room for. */
@Composable
internal fun PageGrid(title: Int, back: () -> Unit, state: LazyGridState = rememberLazyGridState(), backLabel: Int, content: LazyGridScope.() -> Unit) {
    LazyVerticalGrid(
        GridCells.Adaptive(320.dp), Modifier.widthIn(max = 1240.dp).fillMaxSize().imePadding(), state,
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        wide {
            Column(Modifier.fillMaxWidth()) {
                BackButton(stringResource(backLabel), back)
                Title(stringResource(title))
            }
        }
        content()
    }
}

/** Something across all the columns. */
internal fun LazyGridScope.wide(key: Any? = null, content: @Composable () -> Unit) =
    item(key, span = { GridItemSpan(maxLineSpan) }) { content() }

/** Says that the change with [key] wasn't saved, where it was asked for. */
@Composable
internal fun NotSaved(model: SuppliesViewModel, key: String, failed: Int = R.string.act_save_failed) {
    val problem = model.problem?.takeIf { it.key == key } ?: return
    // The message can end up below the edge of the screen
    val requester = remember { BringIntoViewRequester() }
    Message(stringResource(if (problem.gone) R.string.plant_page_problem_gone else failed), error = true,
        modifier = Modifier.bringIntoViewRequester(requester))
    LaunchedEffect(problem) { if (model.shouldBringIntoView()) requester.bringIntoView() }
}
