package app.stikling.numbers

import app.stikling.LocalMenuLabel
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.Loading
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.RecordsPage
import app.stikling.StiklingApplication
import app.stikling.core.money.MoneyLink
import app.stikling.core.storage.RecordStore
import app.stikling.plantform.FormPlace
import app.stikling.plantform.GuardFormPlace
import app.stikling.plants.DiaryText
import app.stikling.plants.OpenPages
import app.stikling.rooms.Message
import app.stikling.supplies.SuppliesScreen
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn

// A host with an explicit destination keeps the old on-page link. When launched directly
// from More (or from Results into the year), the visible and Android back buttons agree.
private fun defaultPageParent(page: NumbersPage): Int = when (page) {
    NumbersPage.Money -> R.string.supplies_supplies_back_to_supplies
    NumbersPage.Results -> R.string.propagate
    NumbersPage.Year -> R.string.today
}

/** A clock reading at one local day and zone. Tests can advance it without changing the device clock. */
internal data class NumbersDay(val date: kotlinx.datetime.LocalDate, val zone: TimeZone)

private fun currentNumbersDay(clock: Clock): NumbersDay {
    val zone = TimeZone.currentSystemDefault()
    return NumbersDay(clock.todayIn(zone), zone)
}

/** Register only while the page is visible. A minute tick reads the clock, not the database. */
private fun visibleNumbersDays(context: Context, readDay: () -> NumbersDay, userChecks: Flow<Unit>): Flow<NumbersDay> {
    val clockEvents = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { trySend(readDay()) }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        trySend(readDay())
        awaitClose { context.unregisterReceiver(receiver) }
    }
    return merge(clockEvents, userChecks.map { readDay() }).distinctUntilChanged()
}

@Composable
internal fun NumbersRoute(view: CollectionView, first: NumbersPage, exit: (NumbersPage) -> Unit, more: () -> Unit,
    addPlant: () -> Unit, addBatch: () -> Unit, onSeedLot: ((String) -> Unit)? = null,
    onPollen: ((String) -> Unit)? = null, initialYear: Int? = null, namedParent: (NumbersPage) -> Int? = ::defaultPageParent) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val owner = sync.active?.takeIf { it.space == view.space }
    val saveController=rememberYearSaveController(owner?.let(::yearOwnerIdentity), view.revision)
    Column {
        // It stands above the page, so it needs the page's own margin.
        YearSaveMessage(saveController, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        if (owner == null) {
            SideEffect { saveController.publish(null) }
            Loading(Modifier.padding(24.dp))
        } else NumbersForOwner(view, app, owner, first, exit, more, addPlant, addBatch,
            onSeedLot = onSeedLot, onPollen = onPollen, saveController = saveController, initialYear = initialYear, namedParent = namedParent)
    }
}

@Composable
internal fun NumbersForOwner(view: CollectionView, app: StiklingApplication, owner: ActiveRecords, first: NumbersPage,
    exit: (NumbersPage) -> Unit, more: () -> Unit, addPlant: () -> Unit, addBatch: () -> Unit,
    currentOwner: () -> ActiveRecords? = { app.sync.state.value.active },
    open: suspend () -> RecordStore = { app.records.open() },
    readDay: () -> NumbersDay = { currentNumbersDay(app.todayClock) },
    onSeedLot: ((String) -> Unit)? = null, onPollen: ((String) -> Unit)? = null,
    saveController: YearSaveController? = null, initialYear: Int? = null, namedParent: (NumbersPage) -> Int? = ::defaultPageParent) {
    RecordsPage(owner) { key(first.name) {
        var page by rememberSaveable { mutableStateOf(first) }
        var detail by rememberSaveable { mutableStateOf(emptyList<String>()) }
        var supply by rememberSaveable { mutableStateOf<String?>(null) }
        val holder = rememberSaveableStateHolder()
        GuardFormPlace(FormPlace.More)
        val systemBack = { if (page != first) page = first else more() }
        val named = namedParent(page)
        val fromResults = page != first
        val backLabel = if (fromResults) R.string.plant_stats_stats_title else named ?: LocalMenuLabel.current
        val up: () -> Unit = if (!fromResults && named != null) { { exit(page) } } else systemBack
        BackHandler(onBack = systemBack)
        if (page != NumbersPage.Year || detail.isNotEmpty() || supply!=null)
            SideEffect { saveController?.unavailable?.invoke() }
        if (detail.isNotEmpty()) OpenPages(app, view, detail,
            if (page == NumbersPage.Money) R.string.money_title else R.string.plant_stats_stats_year_link) { detail = it }
        else if (supply != null) SuppliesScreen(view, { supply = null }, initialPage = supply)
        else holder.SaveableStateProvider(page.name) {
            var year by rememberSaveable(initialYear) { mutableStateOf(initialYear) }
            val language = stringResource(R.string.today_language)
            val resources = LocalContext.current.resources
            val dates = remember(language, resources) { DiaryText(resources, language) }
            var retry by remember { mutableIntStateOf(0) }
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            val latestClock by rememberUpdatedState(readDay)
            var today by remember { mutableStateOf(readDay().date) }
            val userChecks = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
            // Keep the open sheet or chosen year while a same-owner day, zone or sync refresh completes.
            var data by remember(owner, page, language, if (page == NumbersPage.Year) year else null) {
                mutableStateOf<NumbersData?>(null)
            }
            var failed by remember(page, owner) { mutableStateOf(false) }
            var loadedRevision by remember(owner,page) { mutableStateOf<Long?>(null) }
            LaunchedEffect(lifecycle, view, owner, page, language,
                if (page == NumbersPage.Year) year else null, retry) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    visibleNumbersDays(app, { latestClock() }, userChecks).collectLatest { calendar ->
                        today = calendar.date
                        failed = false
                        try {
                            data = withContext(Dispatchers.IO) {
                                readCurrentNumbers(owner, currentOwner, open) { store ->
                                    readNumbers(store, owner, resources, language, calendar.zone, calendar.date, page, year)
                                }
                            }
                            if (data != null) loadedRevision = view.revision
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            data = null
                            failed = true
                        }
                    }
                }
            }
            val read = data
            if (page == NumbersPage.Year && read !is NumbersData.Year)
                SideEffect { if (failed) saveController?.unavailable?.invoke() else saveController?.publish?.invoke(null) }
            when {
                failed -> NumbersBody(backLabel, up, stringResource(when (page) {
                    NumbersPage.Money -> R.string.money_title
                    NumbersPage.Results -> R.string.plant_stats_stats_title
                    NumbersPage.Year -> R.string.more_year
                })) {
                    Message(stringResource(R.string.numbers_read_error), true)
                    OutlineButton(stringResource(R.string.plants_retry), { retry++ })
                }
                read is NumbersData.Money -> MoneyBody(read.page, year, { year = it }, language, dates, up, { line ->
                    when (line.link) {
                        MoneyLink.Plant, MoneyLink.Propagation, MoneyLink.Order -> {
                            val id = line.linkId
                            if (id != null && detail.isEmpty()) detail = listOf(line.link.name.lowercase() + ":" + id)
                        }
                        MoneyLink.Supply -> supply = "stock"
                        MoneyLink.ShoppingList -> supply = "shopping"
                        MoneyLink.SeedLot -> line.linkId?.let { onSeedLot?.invoke(it) }
                        MoneyLink.Pollen -> line.linkId?.let { onPollen?.invoke(it) }
                    }
                }, { target -> (target == MoneyLink.SeedLot && onSeedLot != null) || (target == MoneyLink.Pollen && onPollen != null) }, backLabel = backLabel)
                read is NumbersData.Results -> ResultsBody(read.page, today, language, dates, up,
                    { page = NumbersPage.Year }, addBatch.takeIf { owner.canEdit }, checkDay = { userChecks.tryEmit(Unit) }, backLabel = backLabel)
                read is NumbersData.Year -> YearBody(read.page, today, language, dates, { year = it }, up,
                    { if (detail.isEmpty()) detail = listOf("plant:" + it) }, addPlant.takeIf { owner.canEdit },
                    remember(app, owner) { YearMediaAccess(app, owner, currentOwner) }, saveController, backLabel = backLabel,
                    revision = loadedRevision, photoRevision = app.media.photoRevision,
                    // Before the contextual back button the nested year offered a direct Today link.
                    // Keep the host's shortcut as a separate action; don't label it “Results”.
                    todayShortcut = if (fromResults && named == R.string.today) { { exit(page) } } else null)
                else -> Loading(Modifier.padding(24.dp))
            }
        }
    } }
}
