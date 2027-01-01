package app.stikling.supplies

import app.stikling.Restart
import app.stikling.scrollFar
import app.stikling.assertKept
import app.stikling.awaitNode
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.pressBackInSheet
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SuppliesScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application get() = app.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date

    @After
    fun closeStore() = runBlocking { application.records.close() }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"
    private fun record(kind: String, n: Int, json: String) = RawRecord.read(space, kind, """{"id":"${id(n)}",$json}""")
    private fun supply(n: Int, name: String, more: String = "", kind: String = "Mixing") =
        record("supplies", n, """"name":"$name","kind":"$kind","unit":"Litres"$more""")
    private fun low(n: Int, supply: Int) =
        record("supplyEntries", n, """"supplyId":"${id(supply)}","kind":"RunningLow","at":"2024-01-01T00:00:00Z"""")

    private fun save(vararg records: RawRecord) = runBlocking { application.records.open().saveLocal(records.toList()) }

    private fun show(vararg records: RawRecord, content: @Composable (CollectionView) -> Unit = { SuppliesScreen(it, onBack = {}) }) {
        save(*records)
        val view = CollectionView(space, revision = System.nanoTime())
        application.collectionView.value = view
        app.activityRule.scenario.onActivity { activity -> activity.setContent { StiklingTheme { content(view) } } }
    }

    private fun stock(vararg records: RawRecord) {
        show(*records)
        waitFor("Everything you buy")
        app.onNodeWithText("Stock").performClick()
        waitFor("What you have of the loose things")
    }

    private fun shopping(vararg records: RawRecord) {
        show(*records)
        waitFor("Everything you buy")
        app.onNodeWithText("Shopping list").performClick()
        waitFor("Add something to buy")
    }

    private fun rows(kind: String): List<JsonObject> = runBlocking { application.records.open().list(space, kind) }.map { it.data }
        .filter { it.text("deletedAt") == null }
    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    private fun seen(text: String) = app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String) = app.waitUntil(10_000) { seen(text) }
    private fun waitForGone(text: String) = app.waitUntil(10_000) { !seen(text) }

    /** What a screen reader is told after a change. */
    private fun waitForSaid(text: String) =
        app.waitUntil(10_000) { app.onAllNodes(hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty() }

    private fun tap(description: String) {
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription(description))
        // Nothing can be tapped while a save runs
        app.waitUntil(10_000) { app.onAllNodes(hasContentDescription(description) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithContentDescription(description).performClick()
    }

    private fun field(label: String) = app.onNode(hasSetTextAction() and hasText(label, substring = true)).performScrollTo()

    @Test
    fun theOverviewSaysWhatThereIsAndWhatToUseUp() {
        val opened = "${today.year - 1}-01-10"
        show(supply(1, "LECA"), low(11, 1), supply(2, "Neem oil", ""","openedOn":"$opened","keepsMonths":3""", "Pests"))
        waitFor("USE UP SOON · 1")
        app.onNodeWithText("1 thing to buy").assertIsDisplayed()
        app.onNodeWithText("2 supplies, 1 running low").assertIsDisplayed()
        // The supply to use up opens the stock
        app.onNodeWithText("Neem oil").performClick()
        waitFor("What you have of the loose things")
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("FOR PESTS"))
        app.onNodeWithText("has passed", substring = true).assertExists()
    }

    @Test
    fun aSupplyIsAddedAndAnEmptyNameIsRefused() {
        stock()
        waitFor("No supplies yet")
        app.onNodeWithText("Add a supply").performClick()
        waitFor("What is it for?")
        app.onNodeWithText("Add supply").performScrollTo().performClick()
        waitFor("Give the supply a name.")
        assertTrue(rows("supplies").isEmpty())

        field("Name").performTextInput("Orchid bark")
        app.onNodeWithText("Running low").performScrollTo().performClick()
        app.onNodeWithText("Add supply").performScrollTo().performClick()
        waitForGone("What is it for?")
        waitFor("Orchid bark")
        assertEquals("Orchid bark", rows("supplies").single().text("name"))
        assertEquals("RunningLow", rows("supplyEntries").single().text("kind"))
    }

    @Test
    fun aSupplyIsMarkedCountedBoughtEditedAndDeleted() {
        stock(supply(1, "LECA"))
        tap("Mark LECA: Out")
        app.waitUntil(10_000) { rows("supplyEntries").any { it.text("kind") == "Out" } }

        tap("Counted… LECA")
        waitFor("Counted LECA")
        field("How much is left, in L").performTextInput("abc")
        app.onNodeWithText("Save").performScrollTo().assertIsNotEnabled()
        field("How much is left, in L").performTextReplacement("5")
        app.onNodeWithText("Save").performScrollTo().performClick()
        waitForGone("Counted LECA")
        waitFor("About 5 L, counted")

        tap("Bought… LECA")
        waitFor("Bought LECA")
        field("How much, in L").performTextInput("10")
        field("Price").performTextInput("45")
        app.onNodeWithText("Save").performScrollTo().performClick()
        waitForGone("All optional.")
        app.waitUntil(10_000) { rows("supplyEntries").any { it.text("kind") == "Bought" && it.text("amount") == "10" } }

        tap("Edit LECA")
        waitFor("Edit supply")
        field("Name").performTextReplacement("Clay pebbles")
        app.onNodeWithText("Save changes").performScrollTo().performClick()
        waitForGone("Edit supply")
        waitFor("Clay pebbles")

        tap("Delete Clay pebbles")
        waitFor("It leaves the shopping list too.")
        app.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()
        waitFor("No supplies yet")
        assertTrue(rows("supplies").isEmpty())
    }

    @Test
    fun aFailedSaveIsSaidAndWhatIsTypedStays() {
        stock(supply(1, "LECA"))
        tap("Edit LECA")
        waitFor("Edit supply")
        field("Name").performTextReplacement("Clay pebbles")
        runBlocking { application.records.close() }
        app.onNodeWithText("Save changes").performScrollTo().performClick()
        app.waitUntil(10_000) {
            app.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion) and hasText("saved", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        field("Name").assertTextContains("Clay pebbles")
    }

    @Test
    fun goingBackAsksBeforeWhatIsTypedIsDropped() {
        stock(supply(1, "LECA"))
        tap("Edit LECA")
        waitFor("Edit supply")
        field("Name").performTextReplacement("Clay pebbles")
        app.pressBackInSheet()
        app.waitForIdle()
        app.onNodeWithText("Edit supply").assertExists()
        assertEquals("LECA", rows("supplies").single().text("name"))
    }

    @Test
    fun theOpenPageAndWhatIsTypedSurviveARestart() {
        var registry by mutableStateOf(SaveableStateRegistry(null) { true })
        var alive by mutableStateOf(true)
        show(supply(1, "LECA")) { view ->
            if (alive) CompositionLocalProvider(LocalSaveableStateRegistry provides registry) { SuppliesScreen(view, onBack = {}) }
        }
        waitFor("Everything you buy")
        app.onNodeWithText("Stock").performClick()
        waitFor("LECA")
        tap("Edit LECA")
        waitFor("Edit supply")
        field("Name").performTextReplacement("Clay pebbles")
        val saved = app.runOnUiThread { registry.performSave() }
        app.runOnUiThread { alive = false }
        waitForGone("Edit supply")
        app.runOnUiThread {
            registry = SaveableStateRegistry(saved) { true }
            alive = true
        }
        waitFor("Edit supply")
        field("Name").assertTextContains("Clay pebbles")
    }

    @Test
    fun aLineIsAddedTickedOffGivenAPriceAndPutBack() {
        shopping()
        waitFor("Nothing to buy.")
        app.onNode(hasSetTextAction()).performTextInput("Labels")
        app.onNodeWithText("Add").performClick()
        waitFor("TO BUY")
        app.onNode(hasSetTextAction()).assert(hasText("Labels").not())

        tap("Bought Labels")
        waitFor("BOUGHT TODAY")
        app.onNodeWithText("Add amount, price and where").performClick()
        waitFor("All optional.")
        field("Price").performTextInput("30")
        app.onNodeWithText("Save").performScrollTo().performClick()
        waitForGone("All optional.")
        waitForGone("Add amount, price and where")
        assertEquals("30", rows("shoppingItems").single().text("price"))

        tap("Undo Labels")
        waitForGone("BOUGHT TODAY")
        waitForSaid("The purchase of Labels is undone")
        tap("Remove Labels")
        waitFor("Nothing to buy.")
        waitForSaid("Labels is removed from the list")
        assertTrue(rows("shoppingItems").isEmpty())
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun shoppingFromTheMagnifierReturnsToTheQueryThenTheStockPageUnderMore() {
        app.onNodeWithText("Mere").performClick()
        waitFor("Alt udstyr")
        app.onNodeWithText("Lager").performScrollTo().performClick()
        waitFor("Tilføj en vare")

        app.onNodeWithContentDescription("Søg").performClick()
        waitFor("Søg i det hele")
        app.onNode(hasSetTextAction()).performTextInput("cart")
        waitFor("SIDER · 1")
        app.onNodeWithText("Indkøbsliste").performClick()
        waitFor("Tilføj noget at købe")
        app.onNode(hasSetTextAction()).assertExists() // Local editor, not just a page title.
        app.onNodeWithText("Tilbage til søgning").performClick()
        waitFor("SIDER · 1")
        app.onNode(hasSetTextAction() and hasText("cart")).assertExists()
        app.onNodeWithContentDescription("Luk søgning").performClick()

        waitFor("Tilføj en vare")
        app.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("Alt udstyr")
    }

    @Test
    fun moreShoppingListTicksOnlyTheLooseLineAndLeavesTheSupplyToBuy() {
        save(supply(1, "Synthetic bark"), low(11, 1),
            record("shoppingItems", 1, """"text":"Synthetic labels""""))
        app.onNodeWithText("More").performClick()
        waitFor("All supplies")
        app.onNodeWithText("Shopping list").performScrollTo().performClick()
        waitFor("TO BUY")
        tap("Bought Synthetic labels")
        waitFor("BOUGHT TODAY")
        assertTrue(rows("shoppingItems").single().text("boughtAt") != null)
        assertTrue(rows("supplyEntries").none { it.text("kind") == "Bought" })
        app.onNodeWithContentDescription("Bought Synthetic bark").assertExists()
        tap("Undo Synthetic labels")
        waitForGone("BOUGHT TODAY")
        tap("Remove Synthetic labels")
        waitForGone("Synthetic labels")
        assertTrue(rows("shoppingItems").isEmpty())
        assertTrue(rows("supplies").single().text("name") == "Synthetic bark")
    }

    @Test
    fun aFailedTickIsSaidOnTheLine() {
        shopping(supply(1, "LECA"), low(11, 1))
        waitFor("LECA")
        runBlocking { application.records.close() }
        tap("Bought LECA")
        waitFor("Couldn't save that. Try again.")
        app.onNodeWithText("LECA").assertIsDisplayed()
        assertTrue(rows("supplyEntries").none { it.text("kind") == "Bought" })
    }

    /** Gives the pages a clock that starts at noon on 15 June 2026, and returns how to move it on. */
    private fun clockInJune(): (Duration) -> Unit {
        var ahead = Duration.ZERO
        app.runOnUiThread {
            ViewModelProvider(app.activity, SuppliesViewModel.Factory)[suppliesViewModelKey(space), SuppliesViewModel::class.java].clock = object : Clock {
                override fun now() = Instant.parse("2026-06-15T12:00:00Z") + ahead
            }
        }
        return { ahead += it }
    }

    /** The app leaves the screen and comes to the front again. */
    private fun restart() {
        app.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        app.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    @Test
    fun whatWasBoughtYesterdayIsGoneWhenTheAppComesBack() {
        val wait = clockInJune()
        shopping(record("shoppingItems", 20, """"text":"Labels","boughtAt":"2026-06-15T08:00:00Z""""))
        waitFor("BOUGHT TODAY")
        wait(1.days)
        restart()
        waitForGone("BOUGHT TODAY")
    }

    @Test
    fun aUseByDayThatPassedIsSaidOnStartAndTheOpenSheetStays() {
        val wait = clockInJune()
        stock(supply(1, "LECA", ""","openedOn":"2026-05-15","keepsMonths":1"""))
        waitFor("use by")
        tap("Edit LECA")
        waitFor("Edit supply")
        field("Name").performTextReplacement("Clay pebbles")
        wait(1.days)
        restart()
        waitFor("has passed")
        field("Name").assertTextContains("Clay pebbles")
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-w412dp-h907dp")
    fun aDanishNumberTypedLetterByLetterStaysAsTyped() {
        show(supply(1, "LECA"))
        waitFor("Det du køber")
        app.onNodeWithText("Lager").performScrollTo().performClick()
        waitFor("LECA")
        tap("Købt… LECA")
        waitFor("Købte LECA")
        for (letter in "1.500") field("Hvor meget").performTextInput(letter.toString())
        for (letter in "1.500") field("Pris").performTextInput(letter.toString())
        field("Hvor meget").assertTextContains("1.500")
        field("Pris").assertTextContains("1.500")
        app.onNodeWithText("Skriv tallet uden punktum eller komma ved tusinder.").assertExists()
        app.onNodeWithText("Gem").assertIsNotEnabled()
        assertTrue(rows("supplyEntries").isEmpty())

        field("Pris").performTextReplacement("1.500,50")
        field("Pris").assertTextContains("1.500,50")
        app.onNodeWithText("Gem").assertIsNotEnabled()
        field("Pris").performTextReplacement("1500,50")
        app.onNodeWithText("Gem").performScrollTo().performClick()
        app.waitUntil(10_000) { rows("supplyEntries").any { it.text("kind") == "Bought" } }
        val bought = rows("supplyEntries").single()
        assertEquals("1.5", bought.text("amount"))
        assertEquals("1500.5", bought.text("price"))
    }

    /** What was read on this phone, shown to someone who may only look at it. */
    @Composable
    private fun Viewer(view: CollectionView, page: SuppliesPage) {
        val model: SuppliesViewModel = viewModel(key = suppliesViewModelKey(view.space), factory = SuppliesViewModel.Factory)
        val text = StockText(LocalResources.current, "en")
        LaunchedEffect(Unit) { model.load(view, page, "en", text.mixing, text.pests) }
        val read = model.data(view.space)
        read?.stock?.let { StockPage(model, it.copy(mayEdit = false), text, {}, null) {} }
        read?.shopping?.let { ShoppingPage(model, it.copy(mayEdit = false), text, {}) {} }
    }

    @Test
    fun aViewerSeesTheStockWithoutButtons() {
        show(supply(1, "LECA"), low(11, 1)) { Viewer(it, SuppliesPage.Stock) }
        waitFor("LECA")
        app.onNodeWithText("Running low").assertIsDisplayed()
        for (label in listOf("Add a supply", "Have it", "Bought…", "Counted…", "Edit", "Delete")) app.onNodeWithText(label).assertDoesNotExist()
    }

    @Test
    fun aViewerSeesTheListWithoutButtons() {
        show(supply(1, "LECA"), low(11, 1), record("shoppingItems", 20, """"text":"Labels"""")) { Viewer(it, SuppliesPage.Shopping) }
        waitFor("Labels")
        app.onNodeWithText("LECA").assertIsDisplayed()
        app.onNodeWithText("Add something to buy").assertDoesNotExist()
        app.onNodeWithText("Remove").assertDoesNotExist()
        app.onNodeWithContentDescription("Bought LECA").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-w412dp-h907dp", fontScale = 2f)
    fun theDanishStockReadsWithLargeText() {
        show(supply(1, "LECA"), low(11, 1))
        waitFor("Det du køber")
        app.onNodeWithText("Lager").performScrollTo().performClick()
        waitFor("LECA")
        tap("Slet LECA")
        waitFor("Annuller")
    }

    @Test
    fun theOverviewStaysWhereItWasWhenThePageStartsOver() {
        val opened = ""","openedOn":"${today.year - 1}-01-10","keepsMonths":3"""
        save(*(10..49).map { supply(it, "Supply $it", opened) }.toTypedArray())
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        val restart = Restart(app)
        restart.show { SuppliesScreen(CollectionView(space), onBack = {}) }
        fun row(n: Int) = hasText("Supply $n", substring = true)
        app.awaitNode(row(10) or row(49))
        val far = app.scrollFar(row(10), row(49))

        restart.now()

        app.assertKept(far)
    }
}
