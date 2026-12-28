package app.stikling.orders

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import app.stikling.core.money.MoneyLink
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.FirstRunCard
import app.stikling.Loading
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.money.MoneyLine
import app.stikling.core.money.MoneyLoader
import app.stikling.core.money.MoneyPage
import app.stikling.core.money.MoneyPart
import app.stikling.core.money.MoneyYear
import app.stikling.core.money.showMoney
import app.stikling.core.propagations.potChoice
import app.stikling.core.propagations.usesInches
import app.stikling.core.storage.RecordStore
import app.stikling.plants.DiaryText
import app.stikling.plants.Retry
import app.stikling.problems.BackButton
import app.stikling.problems.Chips
import app.stikling.problems.Heading
import app.stikling.problems.Label
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.Title
import app.stikling.propagations.potName
import app.stikling.rememberKeptGridState
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Keeps the totals for one sign-in and collection while the phone is turned. [MoneyLoader] does the sums.
 */
internal class SpendingViewModel(
    private val app: StiklingApplication, private val active: ActiveRecords, private val language: String,
    private val clock: Clock = Clock.System,
    private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
    private val open: suspend () -> RecordStore = { app.records.open() },
) : ViewModel() {
    var data by mutableStateOf<MoneyPage?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var today by mutableStateOf(clock.now().toLocalDateTime(zone()).date)
        private set
    /** The year picked in the choice, or null for the year the page opens on. */
    var picked by mutableStateOf<Int?>(null)

    private var loading: Job? = null

    fun refresh() {
        // An older read that ends late would put back what a newer one has replaced
        loading?.cancel()
        loading = viewModelScope.launch {
            try {
                val now = clock.now().toLocalDateTime(zone()).date
                val store = open()
                val read = withContext(Dispatchers.Default) {
                    // The same pot names the stock page uses, in the units the person has chosen
                    val inches = store.usesInches(active.person)
                    MoneyLoader(store, active.space, zone(), language) { pot ->
                        potName(potChoice(pot.key.id, pot.data), inches, app.resources)
                    }.load(now)
                }
                today = now
                data = read
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(e)
                failed = data == null || failed
            }
        }
    }

    private fun log(e: Exception) {
        // Only the type and where it was thrown: a message can quote a record.
        Log.e("Spending", "Loading spending failed: ${e.javaClass.name}\n${e.stackTrace.joinToString("\n")}")
    }
}

/** The same one while the spending view is open. Another person, role or collection gets one of its own. */
@Composable
internal fun spendingModel(app: StiklingApplication, active: ActiveRecords, revision: Long): SpendingViewModel {
    val language = stringResource(R.string.today_language)
    val model: SpendingViewModel = viewModel(key = "spending|${active.space.id}|${active.hashCode()}|$language",
        factory = viewModelFactory { initializer { SpendingViewModel(app, active, language) } })
    LifecycleStartEffect(model, revision) {
        model.refresh()
        onStopOrDispose {}
    }
    return model
}

/** What the collection has spent and brought in, year by year, opened from the orders. */
@Composable
internal fun SpendingScreen(collection: CollectionView, active: ActiveRecords, open: (String) -> Unit, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val model = spendingModel(app, active, collection.revision)
    val resources = LocalResources.current
    val language = stringResource(R.string.today_language)
    val days = remember(resources, language) { DiaryText(resources, language) }
    val page = model.data
    val year = page?.yearOnLoad(model.picked)
    // Composed inside the orders, so this back handler is newer than the one that covers the whole app
    BackHandler(onBack = onBack)
    val scroll = rememberKeptGridState("${active.space.id}|spending", ready = page != null)
    val whole: LazyGridScope.(Any?, @Composable () -> Unit) -> Unit = { key, content ->
        item(key, span = { GridItemSpan(maxLineSpan) }) { content() }
    }
    LazyVerticalGrid(
        GridCells.Adaptive(320.dp), Modifier.widthIn(max = 1240.dp).fillMaxSize(), scroll, PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        whole(null) {
            Column {
                BackButton(stringResource(R.string.back), onBack)
                Title(stringResource(R.string.money_title))
                Muted(stringResource(R.string.money_intro), Modifier.padding(top = 4.dp))
                if (page != null && year != null && page.showPicker) {
                    Chips(
                        options = page.years.map { it.year to yearLabel(page, it.year) },
                        picked = { it == year.year },
                        onPick = { model.picked = page.yearAfterPick(it.toString(), year)?.year },
                    )
                }
            }
        }
        when {
            page == null -> whole(null) {
                if (model.failed) Retry(R.string.orders_spending_failed, model::refresh) else Loading(Modifier.padding(32.dp))
            }
            year == null -> whole(null) {
                FirstRunCard(stringResource(R.string.money_title), stringResource(R.string.money_empty))
            }
            else -> {
                item(key = "spent") { SpentPanel(year, language) }
                if (year.showBroughtIn) item(key = "broughtIn") { BroughtInPanel(year, language) }
                for ((part, lines) in year.sections) {
                    whole("part:$part") { Heading(partLabel(part), Modifier.padding(top = 8.dp)) }
                    for ((index, line) in lines.withIndex()) item(key = "line:$part:$index") {
                        MoneyLineRow(line, days, model.today, language, open)
                    }
                }
            }
        }
    }
}

/** What was spent in the year, and the parts it adds up from. */
@Composable
private fun SpentPanel(year: MoneyYear, language: String) {
    Panel {
        Label(stringResource(R.string.money_spent_in, year.year))
        Text(showMoney(year.spent, language), style = MaterialTheme.typography.titleLarge)
        for (part in year.spentParts) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Muted(partLabel(part))
                Text(showMoney(year.totals.getValue(part), language), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** What came back in the year, from plants and cuttings sold. */
@Composable
private fun BroughtInPanel(year: MoneyYear, language: String) {
    Panel {
        Label(stringResource(R.string.money_brought_in))
        Text(showMoney(year.totals.getValue(MoneyPart.BroughtIn), language), style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun partLabel(part: MoneyPart): String = stringResource(when (part) {
    MoneyPart.Plants -> R.string.money_part_plants
    MoneyPart.Shipping -> R.string.money_part_shipping
    MoneyPart.Supplies -> R.string.money_part_supplies
    MoneyPart.Other -> R.string.money_part_other
    MoneyPart.BroughtIn -> R.string.money_brought_in
})

@Composable
private fun yearLabel(page: MoneyPage, year: Int): String =
    if (page.showSoFar(year)) stringResource(R.string.money_year_so_far, year) else year.toString()

/** One line behind the totals: what it was, when, and the amount. */
@Composable
private fun MoneyLineRow(line: MoneyLine, days: DiaryText, today: LocalDate, language: String, open: (String) -> Unit) {
    val page = line.linkId?.let { id ->
        when (line.link) {
            MoneyLink.Order -> "order:$id"
            MoneyLink.Plant -> "plant:$id"
            MoneyLink.Propagation -> "propagation:$id"
            else -> null
        }
    }
    val row = if (page == null) Modifier else Modifier.clickable(role = Role.Button) { open(page) }
    Surface(
        row.fillMaxWidth().semantics(mergeDescendants = true) {},
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    line.name?.ifEmpty { null } ?: stringResource(R.string.money_order_fallback),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    days.date(line.date, today),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                showMoney(line.amount, language),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
