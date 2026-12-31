package app.stikling.orders

import android.content.res.Resources
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.FirstRunCard
import app.stikling.Loading
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.orders.Parcel
import app.stikling.plantform.FormPlace
import app.stikling.plantform.GuardFormPlace
import app.stikling.plants.DiaryText
import app.stikling.plants.OpenPages
import app.stikling.plants.Retry
import app.stikling.plants.newOrderPage
import app.stikling.problems.BackButton
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.OpenRow
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import app.stikling.rememberKeptGridState
import app.stikling.rooms.LinkButton
import kotlinx.datetime.LocalDate

/** The words about an order. */
internal class OrderText(private val resources: Resources, language: String) {
    val days = DiaryText(resources, language)

    private fun text(id: Int, vararg args: Any) = resources.getString(id, *args)

    private fun plants(count: Int) = resources.getQuantityString(R.plurals.ci_plants, count, count)

    private fun expected(day: LocalDate, today: LocalDate) = days.date(day, today)

    /** The line under an order in the list. */
    fun row(order: Parcel, today: LocalDate): String {
        val count = order.lines.size
        if (order.onWay || count == 0) return order.expectedOn?.let { text(R.string.orders_meta_expected, plants(count), expected(it, today)) }
            ?: text(R.string.orders_meta_ordered, plants(count), days.date(order.orderedOn, today))
        val arrived = days.date(order.arrivedOn ?: order.orderedOn, today)
        return if (order.came == count) text(R.string.orders_meta_arrived, arrived, plants(count))
            else text(R.string.orders_meta_arrived_some, arrived, order.came, count)
    }

    /** The line under the title of an order's own page. */
    fun days(order: Parcel, today: LocalDate): String {
        val ordered = days.date(order.orderedOn, today)
        val expected = order.expectedOn
        val arrived = order.arrivedOn
        return when {
            order.onWay && expected != null -> text(R.string.orders_detail_ordered_expected, ordered, expected(expected, today))
            !order.onWay && arrived != null -> text(R.string.orders_detail_ordered_arrived, ordered, days.date(arrived, today))
            else -> text(R.string.orders_detail_ordered, ordered)
        }
    }

    fun money(amount: String) = days.number(amount)
}

@Composable
internal fun orderText(): OrderText {
    val resources = LocalResources.current
    val language = stringResource(R.string.today_language)
    return remember(resources, language) { OrderText(resources, language) }
}

/** The orders of the collection, under More. */
@Composable
internal fun OrdersScreen(collection: CollectionView, active: ActiveRecords, onBack: () -> Unit, backLabel: Int = R.string.back) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    var pages by rememberSaveable(active.space.id) { mutableStateOf(emptyList<String>()) }
    var spending by rememberSaveable(active.space.id) { mutableStateOf(false) }
    var spendingYear by rememberSaveable(active.space.id, active.personId) { mutableStateOf<Int?>(null) }
    val place = rememberLazyGridState()
    GuardFormPlace(FormPlace.More)
    if (pages.isEmpty() && spending) {
        SpendingScreen(collection, active, spendingYear, { spendingYear = it }, open = { pages = listOf(it) }) { spending = false }
    }
    if (pages.isEmpty() && !spending) {
        val model = ordersModel(app, active, collection.revision)
        val text = orderText()
        val data = model.data
        val scroll = rememberKeptGridState(active.space.id, ready = data != null, kept = place)
        val whole: LazyGridScope.(@Composable () -> Unit) -> Unit = { content -> item(span = { GridItemSpan(maxLineSpan) }) { content() } }
        val list: LazyGridScope.(Int, List<Parcel>) -> Unit = { title, orders ->
            if (orders.isNotEmpty()) whole { Heading(stringResource(title), Modifier.padding(top = 8.dp)) }
            for (order in orders) item(key = order.id) {
                OpenRow(order.sellerName.orEmpty(), { pages = listOf("order:${order.id}") }, R.drawable.ic_parcel, alertTile = false,
                    end = order.total.takeIf { order.showTotals }?.let(text::money)) { Muted(text.row(order, model.today)) }
            }
        }
        val new = { pages = listOf(newOrderPage()) }
        LazyVerticalGrid(
            GridCells.Adaptive(320.dp), Modifier.widthIn(max = 1240.dp).fillMaxSize(), scroll, PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            whole {
                Column {
                    BackButton(stringResource(backLabel), onBack)
                    Title(stringResource(R.string.orders_list_title))
                    Muted(stringResource(R.string.orders_list_intro), Modifier.padding(top = 4.dp))
                    LinkButton(stringResource(R.string.orders_spending_link), { spending = true })
                }
            }
            when {
                data == null -> whole { if (model.failed) Retry(R.string.plants_failed, model::refresh) else Loading(Modifier.padding(32.dp)) }
                data.onWay.isEmpty() && data.arrived.isEmpty() -> whole {
                    FirstRunCard(stringResource(R.string.orders_list_title), stringResource(R.string.orders_list_empty),
                        actions = if (data.canEdit) ({ PrimaryButton(stringResource(R.string.orders_list_new), true, new) }) else null)
                }
                else -> {
                    if (data.canEdit) whole { Row { PrimaryButton(stringResource(R.string.orders_list_new), true, new) } }
                    list(R.string.orders_group_on_the_way, data.onWay)
                    list(R.string.orders_group_arrived, data.arrived)
                }
            }
        }
    }
    OpenPages(app, collection, pages, if (spending) R.string.money_title else R.string.orders_list_title) { pages = it }
}
