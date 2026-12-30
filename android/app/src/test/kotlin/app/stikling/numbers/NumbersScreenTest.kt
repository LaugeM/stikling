package app.stikling.numbers

import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.money.*
import app.stikling.core.stats.*
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.plants.DiaryText
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Everything here is local and synthetic. These pages have no save operation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NumbersScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val application get() = app.activity.application as StiklingApplication
    private val today = LocalDate(2026, 12, 24)
    private fun show(content: @Composable () -> Unit) {
        app.activityRule.scenario.onActivity { it.setContent { StiklingTheme { content() } } }
    }
    @After fun close() = runBlocking { application.records.close() }
    @Composable private fun words(language: String = "en") = DiaryText(LocalContext.current.resources, language)

    private val money = MoneyPage(listOf(
        MoneyYear(2026, listOf(MoneyLine(today, "Synthetic sale", "7", MoneyPart.BroughtIn, MoneyLink.Plant, "fixture"))),
        MoneyYear(2025, listOf(MoneyLine(LocalDate(2025, 5, 3), "Synthetic cup", "2.375", MoneyPart.Supplies, MoneyLink.Supply, null)))
    ), today)
    @Test fun januaryMemoryOpensTheOfferedSeasonNotTheCurrentPickerDefault() {
        val owner = ActiveRecords()
        val store = MemoryRecordStore()
        runBlocking { store.saveLocal(listOf(RawRecord.read(owner.space, "plants",
            """{"id":"ab000000-0000-0000-0000-000000000001","acquiredOn":"2026"}"""))) }
        val host = application
        var backed = false
        show { NumbersForOwner(CollectionView(owner.space), host, owner, NumbersPage.Year, { backed = true }, {}, {}, {},
            currentOwner = { owner }, open = { store }, readDay = { NumbersDay(LocalDate(2027, 1, 15), TimeZone.UTC) },
            initialYear = 2026) }
        waitFor(app.activity.getString(R.string.plant_stats_year_heading, 2026))
        val back = app.activity.getString(R.string.today)
        app.onNodeWithText(back).performScrollTo().performClick()
        assertTrue(backed)
    }

    @Test fun aRestoredBatchWithNoRootingAidsLoadsBothStatisticsAndYear() {
        val owner = ActiveRecords()
        val store = MemoryRecordStore()
        val batch = RawRecord.read(owner.space, "propagations",
            """{"id":"ab000000-0000-0000-0000-000000000001","startedOn":"2026-01-01","initialCount":1,"rootingAids":null}""")
        runBlocking { store.saveLocal(listOf(batch)) }
        val host = application
        show { NumbersForOwner(CollectionView(owner.space), host, owner, NumbersPage.Results, {}, {}, {}, {},
            currentOwner = { owner }, open = { store }, readDay = { NumbersDay(today, TimeZone.UTC) }) }
        waitFor(app.activity.getString(R.string.plant_stats_stats_all_heading))
        val year = app.activity.getString(R.string.plant_stats_stats_year_link)
        app.onNodeWithText(year).performScrollTo().performClick()
        waitFor("Your 2026")
        app.onNodeWithText("Try again").assertDoesNotExist()
        assertEquals(batch.data, runBlocking { store.list(owner.space, "propagations").single().data })
    }

    @Test fun allThreeStandaloneEntriesLoadAndSystemBackReturnsToTheirCaller() {
        // Let the real app restore its synthetic signed-out owner before replacing the host content.
        app.waitUntil(12_000) { application.sync.state.value.active?.space == MainSpaces.collection }
        var visible by mutableStateOf<NumbersPage?>(null)
        val exited = mutableListOf<NumbersPage>()
        val pages = listOf(NumbersPage.Money to R.string.money_empty,
            NumbersPage.Results to R.string.plant_stats_stats_empty_title,
            NumbersPage.Year to R.string.plant_stats_year_nothing_hint)
        show {
            val view = CollectionView()
            val back: () -> Unit = { visible?.let { exited.add(it) }; visible = null }
            when (visible) {
                NumbersPage.Money -> NumbersMoneyScreen(view, back, {})
                NumbersPage.Results -> NumbersResultsScreen(view, back, {}, {}, {}, {})
                NumbersPage.Year -> NumbersYearScreen(view, back, {}, {})
                null -> androidx.compose.material3.Text("Synthetic caller")
            }
        }
        for ((entry, empty) in pages) {
            app.runOnIdle { visible = entry }
            waitFor(app.activity.getString(empty))
            app.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitFor("Synthetic caller")
        }
        assertEquals(pages.map { it.first }, exited)
    }

    @Test fun moreAndTheNestedYearShowTheirActualReturnDestinations() {
        app.waitUntil(12_000) { application.sync.state.value.active?.space == MainSpaces.collection }
        var visible by mutableStateOf(true)
        show {
            if (visible) NumbersResultsScreen(CollectionView(), { visible = false }, onAddPlant = {}, onAddBatch = {})
            else androidx.compose.material3.Text("Synthetic caller")
        }
        val link = app.activity.getString(R.string.plant_stats_stats_year_link)
        val results = app.activity.getString(R.string.plant_stats_stats_title)
        val more = app.activity.getString(R.string.more)
        waitFor(link)
        app.onNodeWithText(link).performScrollTo().performClick()
        val backToResults = hasText(results) and hasClickAction()
        app.waitUntil(12_000) { app.onAllNodes(backToResults).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(backToResults).performScrollTo().performClick()
        waitFor(link)
        app.onNode(hasText(more) and hasClickAction()).performScrollTo().performClick()
        waitFor("Synthetic caller")
    }

    @Test fun theYearKeepsTheExplicitTodayShortcutSeparateFromItsResultsParent() {
        app.waitUntil(12_000) { application.sync.state.value.active?.space == MainSpaces.collection }
        var todayVisits = 0
        show { NumbersResultsScreen(CollectionView(), {}, {}, { todayVisits++ }, {}, {}) }
        val link = app.activity.getString(R.string.plant_stats_stats_year_link)
        val results = hasText(app.activity.getString(R.string.plant_stats_stats_title)) and hasClickAction()
        val todayLink = hasText(app.activity.getString(R.string.today)) and hasClickAction()
        waitFor(link)
        app.onNodeWithText(link).performScrollTo().performClick()
        app.waitUntil(12_000) { app.onAllNodes(results).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(todayLink).performScrollTo().performClick()
        assertEquals(1, todayVisits)
        app.onNode(results).performScrollTo().performClick()
        waitFor(link)
    }

    @Test fun explicitSuppliesShortcutKeepsItsLabelAndItsAction() {
        app.waitUntil(12_000) { application.sync.state.value.active?.space == MainSpaces.collection }
        val exits = mutableListOf<String>()
        show { NumbersMoneyScreen(CollectionView(), { exits += "caller" }, onSupplies = { exits += "supplies" }) }
        val supplies = app.activity.getString(R.string.supplies_supplies_back_to_supplies)
        waitFor(supplies)
        app.onNode(hasText(supplies) and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf("supplies"), exits)
    }

    @Test
    @Config(qualifiers = "da-rDK-w320dp-h640dp")
    fun aLongSpendingLineWrapsAtDoubleSizeAndOpensTheSamePlant() {
        val name = "Prøveplante med et langt dansk navn"
        val line = MoneyLine(today, name, "1234.56", MoneyPart.BroughtIn, MoneyLink.Plant, "fixture")
        val page = MoneyPage(listOf(MoneyYear(today.year, listOf(line))), today)
        var opened: String? = null
        show {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                Box(Modifier.width(270.dp)) {
                    MoneyBody(page, null, {}, "da", words("da"), {}, { opened = it.linkId })
                }
            }
        }
        val text = app.onNodeWithText(name, substring = true, useUnmergedTree = true)
        text.performScrollTo()
        val layouts = mutableListOf<TextLayoutResult>()
        text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> assertTrue(action(layouts)) }
        assertTrue(layouts.single().lineCount > 1)
        assertFalse(layouts.single().hasVisualOverflow)
        app.onNode(hasText(name, substring = true) and hasClickAction()).performScrollTo().performClick()
        assertEquals("fixture", opened)
    }

    @Test fun aMoneyOrderDetailShowsAndSpeaksItsParentAndReturnsToMoney() {
        app.waitUntil(12_000) { application.sync.state.value.active?.space == MainSpaces.collection }
        val year = java.time.LocalDate.now().year
        runBlocking {
            val store = application.records.open()
            store.saveLocal(listOf(
                RawRecord.read(MainSpaces.collection, "orders",
                    """{"id":"00000000-0000-4000-8000-000000000001","sellerName":"Synthetic leaf shop","orderedOn":"$year-01-01","shipping":8,"createdAt":"$year-01-01T00:00:00Z"}"""),
                RawRecord.read(MainSpaces.collection, "orderItems",
                    """{"id":"00000000-0000-4000-8000-000000000002","orderId":"00000000-0000-4000-8000-000000000001","name":"Synthetic fern","price":12,"createdAt":"$year-01-01T00:00:00Z"}"""),
            ))
        }
        show { NumbersMoneyScreen(CollectionView(MainSpaces.collection), {}) }
        val shippingLine = hasText("Synthetic leaf shop", substring = true) and hasClickAction()
        app.waitUntil(12_000) { app.onAllNodes(shippingLine).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(shippingLine).performScrollTo().performClick()
        waitFor("Add file")
        val label = app.activity.getString(R.string.money_title)
        app.onNodeWithText(label, useUnmergedTree = true).assertExists().assert(hasNoClickAction())
        app.onAllNodes(hasText(app.activity.getString(R.string.back)) and hasClickAction()).assertCountEquals(0)
        val button = app.onAllNodes(hasText(label) and hasClickAction()).assertCountEquals(1)[0]
        button.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        button.performScrollTo().performClick()
        app.waitUntil(12_000) { app.onAllNodes(shippingLine).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun crossRowsExposeOnlyDestinationsProvidedByTheHost() {
        val page = MoneyPage(listOf(MoneyYear(2026, listOf(
            MoneyLine(today, "Synthetic seed", "11", MoneyPart.BroughtIn, MoneyLink.SeedLot, "lot-1"),
            MoneyLine(today, "Synthetic pollen", "9", MoneyPart.BroughtIn, MoneyLink.Pollen, "pollen-1"),
            MoneyLine(today, "Missing id", "3", MoneyPart.BroughtIn, MoneyLink.SeedLot, null)
        ))), today)
        var picked: String? = null
        show { MoneyBody(page, null, {}, "en", words(), {}, { picked = it.linkId }, { it == MoneyLink.SeedLot }) }
        app.onNodeWithText("Synthetic seed", substring = true).performScrollTo().performClick()
        assertEquals("lot-1", picked)
        app.onNodeWithText("Synthetic pollen", substring = true).assert(hasNoClickAction())
        app.onNodeWithText("Missing id", substring = true).assert(hasNoClickAction())
    }

    @Test fun yearExportCountFollowsLeavingOutAndPuttingBackCards() {
        val owner=ActiveRecords()
        val media=YearMediaAccess(application,owner,{owner})
        val page=YearPage(2026,listOf(2026),true,1,listOf(0 to 1),0,0,0,0,false,false,0,
            null,null,null,null,0,emptyList())
        show { YearBody(page,today,"en",words(),{}, {}, {}, null, media) }
        waitFor("Share all 2")
        app.onNodeWithText("Leave out").performScrollTo().performClick()
        waitFor("Share all 1")
        app.onNodeWithText("Left out").assertExists()
        app.onNodeWithText("Put back").performScrollTo().performClick()
        waitFor("Share all 2")
        app.onNodeWithText("Next card").performScrollTo().performClick()
        app.onNodeWithText("Leave out").performScrollTo().performClick()
        waitFor("Share all 1")
    }

    @Test fun yearSavePickerRestoresBeforeDeckAndCopiesTheActualFile() = restoredYearSave(false)
    @Test fun yearSavePickerRefusesToCopyWhenOwnerChangedDuringRecreation() = restoredYearSave(true)

    /** No external activity: a synthetic ActivityResultRegistry stands in for the platform document picker.
     * Both the registry and Compose saved state are reconstructed before the returned URI is dispatched. */
    private fun restoredYearSave(changedOwner: Boolean) {
        class Picker : androidx.activity.result.ActivityResultRegistry() {
            var code: Int? = null
            override fun <I,O> onLaunch(requestCode: Int,
                contract: androidx.activity.result.contract.ActivityResultContract<I,O>, input: I,
                options: androidx.core.app.ActivityOptionsCompat?) {
                assertEquals(Intent.ACTION_CREATE_DOCUMENT, (input as Intent).action)
                code=requestCode
            }
        }
        val original=ActiveRecords()
        val alternate=ActiveRecords(Login("synthetic-second"),"synthetic-second","collection",CollectionRole.Viewer)
        val card=YearCardWords("title","Synthetic deck",null,emptyList(),"Synthetic deck")
        val bytes=byteArrayOf(11,22,33,44,55)
        val folder=java.io.File(application.cacheDir,"year-cards/"+java.util.UUID.randomUUID()).apply { mkdirs() }
        val file=java.io.File(folder,"stikling-2026-title.jpg").apply { writeBytes(bytes) }
        val output=java.io.File.createTempFile("year-fake-picker-", ".jpg", application.cacheDir)
        var owner by mutableStateOf(original)
        var picker by mutableStateOf(Picker())
        var registry by mutableStateOf(SaveableStateRegistry(null) { true })
        var visible by mutableStateOf(true)
        var deckLoaded by mutableStateOf(true)
        show {
            if (visible) {
                val registryOwner=remember(picker) { object: androidx.activity.result.ActivityResultRegistryOwner {
                    override val activityResultRegistry: androidx.activity.result.ActivityResultRegistry=picker
                } }
                CompositionLocalProvider(LocalSaveableStateRegistry provides registry,
                    androidx.activity.compose.LocalActivityResultRegistryOwner provides registryOwner) {
                    val media=remember(owner) { YearMediaAccess(application,owner,{owner}) }
                    val snapshot=YearSaveSnapshot(2026,listOf(YearArtwork(card,emptyList(),YearCardFormat.Square)),media)
                    val controller=rememberYearSaveController(yearOwnerIdentity(owner))
                    val loaded=snapshot.takeIf { deckLoaded }
                    SideEffect { controller.publish(loaded) }
                    val scope=rememberCoroutineScope()
                    OutlineButton("Synthetic save",{
                        scope.launch { controller.save(file,"image/jpeg",snapshot) }
                    },enabled=!controller.busy)
                    YearSaveMessage(controller)
                }
            }
        }
        try {
            app.onNodeWithText("Synthetic save").performClick()
            app.waitUntil(12_000) { picker.code!=null }
            val code=checkNotNull(picker.code)
            val state=app.runOnUiThread { registry.performSave() }
            val resultState=android.os.Bundle()
            app.runOnUiThread { picker.onSaveInstanceState(resultState) }
            app.runOnIdle { visible=false };app.waitForIdle()
            app.runOnIdle {
                registry=SaveableStateRegistry(state) { true }
                picker=Picker().apply { onRestoreInstanceState(resultState) }
                if (changedOwner) owner=alternate
                deckLoaded=false;visible=true
            }
            app.waitForIdle()
            app.runOnUiThread { picker.dispatchResult(code,android.app.Activity.RESULT_OK,
                Intent().setData(android.net.Uri.fromFile(output))) }
            if (changedOwner) {
                waitFor(app.activity.getString(R.string.numbers_year_save_failed))
                assertEquals(0L,output.length())
            } else {
                app.waitForIdle()
                assertEquals("No output before the restored deck is loaded",0L,output.length())
                app.onNodeWithText("Synthetic save").assertIsNotEnabled()
                app.runOnIdle { deckLoaded=true }
                waitFor(app.activity.getString(R.string.numbers_year_saved))
                assertArrayEquals(bytes,output.readBytes())
            }
        } finally { output.delete();folder.deleteRecursively() }
    }

    @Test fun moneySeparatesSalesAndCostsAndKeepsYearWhenThePageIsCovered() {
        var pickedId: String? = null
        var cover by mutableStateOf(false)
        show {
            val holder = rememberSaveableStateHolder()
            if (!cover) holder.SaveableStateProvider("money") {
                var picked by rememberSaveable { mutableStateOf<Int?>(null) }
                MoneyBody(money, picked, { picked = it }, "en", words(), {}, { pickedId = it.linkId })
            }
        }
        app.onNodeWithText("Spent in 2026").assertExists()
        app.onNodeWithText("0").assertExists()
        app.onNodeWithText("Synthetic sale", substring = true).performScrollTo().performClick()
        assertEquals("fixture", pickedId)
        app.onNodeWithText("Year: 2026 so far").performScrollTo().performClick()
        app.onNodeWithText("2025").performClick()
        app.onNodeWithText("Spent in 2025").assertExists()
        app.onNodeWithText("2.38").assertExists()
        app.runOnIdle { cover = true }; app.waitForIdle()
        app.runOnIdle { cover = false }; app.waitForIdle()
        app.onNodeWithText("Spent in 2025").assertExists()
        app.onNodeWithText("Synthetic sale", substring = true).assertDoesNotExist()
    }

    @Test fun moneyEmptyHasNoYearPickerAndNoInventedPrices() {
        show { MoneyBody(MoneyPage(emptyList(), today), null, {}, "en", words(), {}, {}) }
        app.onNodeWithText("Nothing has a price yet.", substring = true).assertExists()
        app.onNodeWithText("Year:", substring = true).assertDoesNotExist()
        app.onNodeWithText("Spent in", substring = true).assertDoesNotExist()
    }

    private fun results(row: ResultsRow?) = ResultsPage(row, emptyList(), emptyList(), emptyList(), emptyList(),
        emptyList(), null, emptyMap(), emptyMap(), emptyList())

    @Test fun clearingTheReadyDateKeepsTheChosenTypeAndMedium() {
        show { ResultsBody(results(ResultsRow(2, 2, 0, 0, listOf(4))), today, "en", words(), {}, {}, null) }
        app.onNodeWithText("Ready by a date?").performScrollTo().performClick()
        app.onNodeWithText("Type:", substring = true).performScrollTo().performClick()
        app.onNodeWithText("Corm").performClick()
        app.onNodeWithText("Grows in:", substring = true).performScrollTo().performClick()
        app.onNodeWithText("Perlite").performClick()
        app.onNodeWithText("Rooted by").performScrollTo().performClick()
        app.onNodeWithText("Choose date").performClick()
        app.onNodeWithText("This needs", substring = true).assertExists()
        app.onNodeWithText("Clear date").performScrollTo().performClick()
        app.onNodeWithText("This needs", substring = true).assertDoesNotExist()
        app.onNodeWithText("No day picked").assertExists()
        app.onNodeWithText("Type: Corm").assertExists()
        app.onNodeWithText("Grows in: Perlite").assertExists()
    }

    private class VisibleRoute : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    /** Exercise the entire route. No Compose state, sync revision or user action changes at midnight. */
    private fun yearAroundMidnight(foreground: Boolean) {
        val owner = ActiveRecords()
        val store = runBlocking { application.records.open() }
        val appContext = application
        val clock = java.util.concurrent.atomic.AtomicReference(NumbersDay(LocalDate(2026, 12, 31), TimeZone.UTC))
        val opens = java.util.concurrent.atomic.AtomicInteger()
        val life = app.runOnUiThread { VisibleRoute().apply { registry.currentState = Lifecycle.State.RESUMED } }
        val historical = RawRecord.read(owner.space, "plants",
            """{"id":"00000000-0000-4000-8000-000000000075","createdAt":"2025-01-03T12:00:00Z","nickname":"Calendar fixture"}""")
        runBlocking { store.saveLocal(listOf(historical)) }
        show {
            CompositionLocalProvider(LocalLifecycleOwner provides life) {
                NumbersForOwner(CollectionView(owner.space), appContext, owner, NumbersPage.Year, {}, {}, {}, {},
                    currentOwner = { owner }, open = { opens.incrementAndGet(); store }, readDay = clock::get)
            }
        }
        waitFor("Your 2026")
        assertEquals(1, opens.get())
        if (!foreground) app.runOnIdle { life.registry.currentState = Lifecycle.State.CREATED }
        clock.set(NumbersDay(LocalDate(2027, 1, 1), TimeZone.UTC))
        if (foreground) {
            app.runOnIdle { appContext.sendBroadcast(Intent(Intent.ACTION_DATE_CHANGED).setPackage(appContext.packageName)) }
        } else app.runOnIdle { life.registry.currentState = Lifecycle.State.RESUMED }
        waitFor("Your 2027")
        assertEquals("The date changed, not the collection or the page.", 2, opens.get())
        app.onNodeWithText("Year: 2027 so far").performScrollTo().performClick()
        app.onNodeWithText("2025").performClick()
        waitFor("Your 2025")
        assertEquals(3, opens.get())
        if (!foreground) app.runOnIdle { life.registry.currentState = Lifecycle.State.CREATED }
        clock.set(NumbersDay(LocalDate(2027, 1, 2), TimeZone.UTC))
        if (foreground) {
            app.runOnIdle {
                appContext.sendBroadcast(Intent(Intent.ACTION_DATE_CHANGED).setPackage(appContext.packageName))
                appContext.sendBroadcast(Intent(Intent.ACTION_TIME_TICK).setPackage(appContext.packageName))
            }
        } else app.runOnIdle { life.registry.currentState = Lifecycle.State.RESUMED }
        // The historical heading stays the same. A counter check alone does not deliver queued broadcasts.
        app.waitUntil(12_000) {
            shadowOf(Looper.getMainLooper()).idle()
            opens.get() >= 4
        }
        app.waitForIdle()
        app.onNodeWithText("Your 2025").assertExists()
        assertEquals("One refresh; duplicate signals or foregrounding must not start a second read.", 4, opens.get())
    }

    @Test fun midnightOnTheVisiblePageRefreshesTheYearExactlyOnce() = yearAroundMidnight(true)

    @Test fun returningFromTheBackgroundReadsTheNewLocalDayExactlyOnce() = yearAroundMidnight(false)

    @Test fun smallCountNeverLooksLikeACertainPercentage() {
        show { ResultsBody(results(ResultsRow(2, 2, 0, 0, listOf(4))), today, "en", words(), {}, {}, null) }
        app.onNodeWithText("2 of 2 made it").assertExists()
        app.onNodeWithText("Rooted in 4 days").assertExists()
        app.onNodeWithContentDescription("100% made it").assertDoesNotExist()
    }
    @Test fun largerCountHasAnAccessiblePercentage() {
        show { ResultsBody(results(ResultsRow(2, 4, 1, 0, listOf(4, 8))), today, "en", words(), {}, {}, null) }
        app.onNodeWithText("80% made it · 4 of 5").assertExists()
        app.onNodeWithContentDescription("80% made it").assertExists()
        app.onNodeWithText("4 to 8 days over 2 batches", substring = true).assertExists()
    }

    private fun waitFor(text: String) {
        app.waitUntil(12_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun viewerAndHelperReadTheActualRouteButCannotStartANewPropagation() {
        var role by mutableStateOf(CollectionRole.Viewer)
        val login = Login("synthetic")
        var starts = 0
        show {
            val owner = remember(role) { ActiveRecords(login, "person", "collection", role) }
            NumbersForOwner(CollectionView(owner.space), application, owner, NumbersPage.Results, {}, {}, {}, { starts++ },
                currentOwner = { owner })
        }
        for (r in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            app.runOnIdle { role = r }
            waitFor("No propagations yet.")
            app.onNodeWithText("Start a propagation").assertDoesNotExist()
        }
        app.runOnIdle { role = CollectionRole.Editor }
        waitFor("Start a propagation")
        app.onNodeWithText("Start a propagation").performScrollTo().performClick()
        assertEquals(1, starts)
    }

    @Test fun failedReadShowsRetryAndThenTheActualEmptyScreen() {
        val owner = ActiveRecords()
        // Capture the real synthetic SQL store on the test thread, not the Compose test rule from Dispatchers.IO.
        val store = runBlocking { application.records.open() }
        val empty = app.activity.getString(R.string.money_empty)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        show {
            NumbersForOwner(CollectionView(owner.space), application, owner, NumbersPage.Money, {}, {}, {}, {},
                currentOwner = { owner }, open = {
                    if (calls.incrementAndGet() == 1) error("synthetic read problem")
                    store
                })
        }
        waitFor("Try again")
        assertEquals("There is one initial read", 1, calls.get())
        app.onNodeWithText("Try again").performClick()
        try { waitFor(empty) } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Calls=" + calls.get() + "; expected=" + empty + "; tree=" +
                app.onRoot(useUnmergedTree = true).printToString(15), e)
        }
        app.onNodeWithText("Try again").assertDoesNotExist()
        assertEquals(2, calls.get())
    }

    @Test fun privateLossStaysOffYearCardsAndLinkedPlantCanOpen() {
        val subject = YearSubject("lost-fixture", "Synthetic private plant", null, null, null, null, null, null)
        val page = YearPage(2026, listOf(2026, 2025), true, 1, listOf(0 to 1), 0, 0, 0, 0, false, false,
            0, null, null, null, null, 0, listOf(Loss(subject, today, "synthetic cause")))
        var opened = ""
        show { YearBody(page, today, "en", words(), {}, {}, { opened = it }, null) }
        app.onNodeWithText("1 of 2").assertExists()
        app.onNodeWithText("Previous card").assertIsNotEnabled()
        app.onNodeWithText("Next card").performScrollTo().performClick()
        app.onNodeWithText("2 of 2").assertExists()
        app.onNodeWithText("Next card").assertIsNotEnabled()
        app.onNodeWithContentDescription("synthetic cause", substring = true).assertDoesNotExist()
        app.onNodeWithText("Synthetic private plant", substring = true).performScrollTo().performClick()
        assertEquals("lost-fixture", opened)
    }

    @Test fun interruptedOpenAndSupersededReadNeverReturnOldOwnersData() = runBlocking {
        val store = application.records.open()
        val a = ActiveRecords(Login("A"), "A", "A", CollectionRole.Editor)
        val b = ActiveRecords(Login("B"), "B", "B", CollectionRole.Helper)
        var current = a
        var reads = 0
        assertNull(readCurrentNumbers(a, { current }, { current = b; store }) { reads++; "old data" })
        assertEquals(0, reads)
        current = a
        assertNull(readCurrentNumbers(a, { current }, { store }) { reads++; current = b; "late data" })
        assertEquals(1, reads)
        assertEquals("new", readCurrentNumbers(b, { current }, { store }) { "new" })
    }

    @Test fun openFailureCanBeRetriedWithoutWrites() = runBlocking {
        val owner = ActiveRecords()
        val store = application.records.open()
        var attempts = 0
        val open = suspend { if (++attempts == 1) error("synthetic failure") else store }
        val run = suspend { readCurrentNumbers(owner, { owner }, open) {
            readNumbers(it, owner, application.resources, "en", TimeZone.UTC, today, NumbersPage.Money, null)
        } }
        assertTrue(runCatching { run() }.isFailure)
        val page = (run() as NumbersData.Money).page
        assertEquals(emptyList<MoneyYear>(), page.years)
        assertEquals(2, attempts)
        assertTrue(store.list(owner.space, "plants").isEmpty())
    }

    @Test fun rereadingAfterLocalDeletionRemovesTheOldPrice() = runBlocking {
        val store = application.records.open()
        val owner = ActiveRecords()
        val id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        fun plant(gone: Boolean): RawRecord {
            val removed = if (gone) ""","deletedAt":"2026-01-03T00:00:00Z"""" else ""
            return RawRecord.read(MainSpaces.collection, "plants",
                """{"id":"$id","nickname":"fixture","createdAt":"2026-01-01T00:00:00Z","pricePaid":3,"origin":"Bought"$removed}""")
        }
        suspend fun read() = (readNumbers(store, owner, application.resources, "en", TimeZone.UTC,
            today, NumbersPage.Money, null) as NumbersData.Money).page
        store.saveLocal(listOf(plant(false)))
        assertTrue(read().years.isNotEmpty())
        store.saveLocal(listOf(plant(true)))
        assertTrue(read().years.isEmpty())
    }
    @Test fun chosenYearSurvivesSavedStateRestoreButNeverCrossesCollections() {
        val a = ActiveRecords(Login("syntheticA"), "A", "A", CollectionRole.Editor)
        val b = ActiveRecords(Login("syntheticB"), "B", "B", CollectionRole.Editor)
        var owner by mutableStateOf(a)
        var alive by mutableStateOf(true)
        var registry by mutableStateOf(SaveableStateRegistry(null) { true })
        val current = java.time.LocalDate.now().year
        fun row(o: ActiveRecords, n: Int, year: Int) = RawRecord.read(o.space,"plants",
            """{"id":"00000000-0000-4000-8000-${n.toString().padStart(12, '0')}","createdAt":"$year-06-02T00:00:00Z","pricePaid":2,"nickname":"synthetic-$year"}""")
        runBlocking {
            val store = application.records.open()
            store.saveLocal(listOf(row(a, 1, current), row(a, 2, current - 1)))
            store.saveLocal(listOf(row(b, 3, current - 2)))
        }
        show {
            if (alive) CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                NumbersForOwner(CollectionView(owner.space), application, owner, NumbersPage.Money, {}, {}, {}, {},
                    currentOwner = { owner })
            }
        }
        // There are exactly two years for A; local date may differ from the fixture, hence the text prefix.
        waitFor("Spent in $current")
        app.onNodeWithText("Year: $current", substring = true).performScrollTo().performClick()
        app.onNodeWithText((current - 1).toString()).performClick()
        waitFor("Spent in ${current - 1}")
        val saved = app.runOnUiThread { registry.performSave() }
        app.runOnIdle { alive = false }; app.waitForIdle()
        app.runOnIdle { registry = SaveableStateRegistry(saved) { true }; alive = true }
        waitFor("Spent in ${current - 1}")
        app.runOnIdle { owner = b }
        waitFor("Spent in ${current - 2}")
        app.onNodeWithText("synthetic-${current - 1}", substring = true).assertDoesNotExist()
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-rDK-w640dp-h360dp-land", fontScale = 2f)
    fun DanishLargeTextInLandscapeKeepsTotalsAndLastPriceReachable() {
        show { MoneyBody(money, 2025, {}, "da", words("da"), {}, {}) }
        app.onNodeWithText("2,38").performScrollTo().assertIsDisplayed()
        app.onNodeWithText("Synthetic cup", substring = true).performScrollTo().assertIsDisplayed()
    }
}
