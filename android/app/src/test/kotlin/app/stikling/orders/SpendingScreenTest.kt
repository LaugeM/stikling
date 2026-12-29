package app.stikling.orders

import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.Restart
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordSpace
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The spending view opened from the orders, in the real app with its own database, on a phone without an account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpendingScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun await(what: SemanticsMatcher) = ui.waitUntil(15_000) { ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }
    private fun awaitGone(what: SemanticsMatcher) = ui.waitUntil(15_000) { ui.onAllNodes(what).fetchSemanticsNodes().isEmpty() }
    private fun button(text: String) = hasText(text) and hasClickAction()
    private fun tap(text: String) {
        await(button(text))
        ui.onAllNodes(button(text)).onLast().performScrollTo().performClick()
    }
    private fun put(vararg records: Pair<String, String>, space: RecordSpace = MainSpaces.collection) =
        runBlocking { app.records.open().saveLocal(records.map { (kind, json) -> record(kind, json, space) }) }

    private fun openSpending() {
        ui.onNodeWithText("More").performClick()
        tap("Orders")
        tap("See what you have spent")
    }

    private val year = LocalDate.now().year

    @Test
    fun theTotalsFollowTheYearThatIsPicked() {
        put(
            "plants" to """{"id":"${id(1)}","nickname":"Fern","pricePaid":20,"acquiredOn":"$year-03-01","createdAt":"$year-03-01T00:00:00Z"}""",
            "plants" to """{"id":"${id(2)}","nickname":"Ivy","pricePaid":5,"acquiredOn":"${year - 1}-06-01","createdAt":"${year - 1}-06-01T00:00:00Z"}""",
        )
        openSpending()
        await(hasText("Spent in $year"))
        // The chip of the year we are in says how far into it the total is
        await(hasText("$year so far"))
        tap("${year - 1}")
        await(hasText("Spent in ${year - 1}"))
        await(hasText("5"))
        awaitGone(hasText("20"))
    }

    @Test
    fun nothingWithAPriceSaysSo() {
        put("plants" to """{"id":"${id(1)}","nickname":"Fern","createdAt":"$year-03-01T00:00:00Z"}""")
        openSpending()
        await(hasText("Nothing has a price yet", substring = true))
    }

    @Test
    fun thePartsAndTheirLinesAreShown() {
        put(
            "orders" to """{"id":"${id(1)}","sellerName":"Leaf shop","orderedOn":"$year-12-01","shipping":8,"createdAt":"$year-12-01T00:00:00Z"}""",
            "orderItems" to """{"id":"${id(2)}","orderId":"${id(1)}","name":"Fern","price":12,"createdAt":"$year-12-01T00:00:00Z"}""",
        )
        openSpending()
        await(hasText("Spent in $year"))
        await(hasText("20"))
        await(hasText("Plants"))
        await(hasText("Shipping"))
        await(hasText("Fern"))
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Leaf shop"))
        tap("Leaf shop")
        await(hasText("Add file"))
        tap("Money")
        await(hasText("Spent in $year"))
    }

    @Test
    fun backReturnsToTheOrders() {
        openSpending()
        await(hasText("Nothing has a price yet", substring = true))
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        await(hasText("Plants you've bought, until the box arrives."))
    }

    /** The same visible and spoken parent name belongs to one button, in either language. */
    private fun returnFromSpending() {
        val label = ui.activity.getString(R.string.orders_list_title)
        ui.onNodeWithText(label, useUnmergedTree = true).assertExists().assert(hasNoClickAction())
        ui.onAllNodes(button(ui.activity.getString(R.string.back))).assertCountEquals(0)
        val button = ui.onAllNodes(button(label)).assertCountEquals(1)[0]
        button.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        button.performScrollTo().performClick()
        await(hasText(ui.activity.getString(R.string.orders_list_intro)))
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun theDanishReturnShowsAndSpeaksTheOrdersDestination() {
        ui.onNodeWithText(ui.activity.getString(R.string.more)).performClick()
        tap(ui.activity.getString(R.string.orders_list_title))
        tap(ui.activity.getString(R.string.orders_spending_link))
        await(hasText(ui.activity.getString(R.string.money_empty)))
        returnFromSpending()
    }

    @Test
    fun theSpendingIsStillOpenAfterThePageStartsOver() {
        ui.waitUntil(10_000) { app.sync.state.value.active != null }
        val active = app.sync.state.value.active!!
        val restart = Restart(ui)
        restart.show { OrdersScreen(CollectionView(MainSpaces.collection), active, onBack = {}) }
        tap("See what you have spent")
        await(hasText("Nothing has a price yet", substring = true))

        restart.now()

        await(hasText("Nothing has a price yet", substring = true))
        returnFromSpending()
    }
}
