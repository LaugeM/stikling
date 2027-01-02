package app.stikling.swap

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.awaitNode
import app.stikling.core.storage.MainSpaces
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TradingListEntryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    @After fun close() = runBlocking { app.records.close() }

    private fun open(label: Int) {
        ui.waitUntil(20_000) { ui.onAllNodes(isRoot()).fetchSemanticsNodes(); app.sync.state.value.active?.space == space }
        ui.onNodeWithText(app.getString(R.string.more)).performClick()
        ui.onNodeWithText(app.getString(label)).performScrollTo().performClick()
    }

    @Test fun emptySwapActuallyOpensThePlantList() {
        open(R.string.offer_swaptitle)
        val go = hasText(app.getString(R.string.offer_swapgotoplants)) and hasClickAction()
        ui.awaitNode(go)
        ui.onNode(go).performScrollTo().performClick()
        ui.awaitNode(hasText(app.getString(R.string.plants)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        val intro = hasText(app.getString(R.string.plant_list_intro))
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(intro)
        ui.onNode(intro).assertIsDisplayed()
        val add = hasText(app.getString(R.string.plant_list_first_add)) and hasClickAction()
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(add)
        ui.onNode(add).assertIsEnabled()
        ui.onNode(go).assertDoesNotExist()
    }

    @Test @Config(qualifiers = "da-rDK-w360dp-h800dp", fontScale = 2f)
    fun shoppingFromMoreAddsExactlyOneInventedItem() {
        open(R.string.supplies_stock_shopping_page_title)
        val name = "Prøvepotte i fiktiv farve"
        ui.awaitNode(hasSetTextAction())
        ui.onNode(hasSetTextAction()).performTextInput(name)
        ui.onNodeWithText(app.getString(R.string.supplies_stock_shopping_add_button)).performScrollTo().performClick()
        ui.waitUntil(20_000) { ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            runBlocking { app.records.open().list(space, "shoppingItems").size == 1 } }
        assertEquals(1, runBlocking { app.records.open().list(space, "shoppingItems").count { name in it.json } })
    }
}
