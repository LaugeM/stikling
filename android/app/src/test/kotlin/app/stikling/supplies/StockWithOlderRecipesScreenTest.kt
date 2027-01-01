package app.stikling.supplies

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StockWithOlderRecipesScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After fun closeStore() = runBlocking { app.records.close() }

    private fun seed() {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        fun row(kind: String, n: Int, fields: String) =
            RawRecord.read(MainSpaces.collection, kind, """{"id":"${id(n)}",$fields}""")
        runBlocking {
            app.records.open().saveLocal(listOf(
                row("supplies", 1, """"name":"Mint drops","kind":"Water","unit":"Millilitres""""),
                row("supplies", 2, """"name":"Paper labels","kind":"Other","unit":"Packs""""),
                row("supplyEntries", 3, """"supplyId":"${id(1)}","kind":"Counted","amount":7.5,"at":"2026-03-05T12:00:00Z""""),
                row("supplyEntries", 4, """"supplyId":"${id(1)}","kind":"RunningLow","at":"2026-03-06T12:00:00Z""""),
                row("supplyEntries", 5, """"supplyId":"${id(2)}","kind":"Out","at":"2026-03-06T12:00:00Z""""),
                row("treatmentRecipes", 6, """"name":"Trial A","ingredients":null"""),
                row("treatmentRecipes", 7, """"name":"Trial B","ingredients":[null,{"name":"Soap"}]"""),
            ))
        }
    }

    private fun waitFor(label: String) =
        ui.waitUntil(10_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }

    private fun stockFromMore(summary: String, amount: String) {
        seed()
        val stock = app.getString(R.string.supplies_stock_shopping_stock_link)
        val allSupplies = app.getString(R.string.more_all_supplies)
        ui.onNodeWithText(app.getString(R.string.more)).performClick()
        waitFor(allSupplies)
        ui.onNodeWithText(allSupplies).performScrollTo().performClick()
        waitFor(app.getString(R.string.supplies_supplies_supplies_intro))
        val stockRow = hasText(stock) and hasText(summary)
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(stockRow)
        ui.onNode(stockRow).assertHasClickAction().performClick()
        waitFor(app.getString(R.string.supplies_stock_stock_intro))

        // One readable group, not separate unrelated labels somewhere in the list.
        val drops = hasText("Mint drops") and hasText(app.getString(R.string.supplies_stock_level_low)) and
            hasText(amount, substring = true)
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(drops)
        ui.onNode(drops).assertExists()
        val layout = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(amount, substring = true, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
        val text = layout.single()
        assertFalse(text.didOverflowHeight)
        assertTrue(text.lineCount > 0)
        for (i in 0 until text.lineCount) {
            assertFalse(text.isLineEllipsized(i))
            assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }

        val labels = hasText("Paper labels") and hasText(app.getString(R.string.supplies_stock_level_out))
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(labels)
        ui.onNode(labels).assertExists()

        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(stockRow)
        ui.onNode(stockRow).assertHasClickAction()
    }

    @Test @Config(sdk = [34], qualifiers = "en-rGB-w320dp-h640dp", fontScale = 2f)
    fun oldRecipesDoNotHideStockAmountsAndLowLevels() =
        stockFromMore("2 supplies, 2 running low", "About 7.5 ml, counted")

    @Test @Config(sdk = [34], qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2f)
    fun oldRecipesDoNotHideStockAmountsAndLowLevelsInDanish() =
        stockFromMore("2 varer, 2 ved at løbe tør", "Cirka 7,5 ml, talt op")
}
