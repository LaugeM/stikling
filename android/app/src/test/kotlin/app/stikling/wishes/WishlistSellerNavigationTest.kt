package app.stikling.wishes

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.awaitNode
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.reachItem
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WishlistSellerNavigationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val sellerName = "Leaf and Lantern Nursery"
    private val targetNote = "The stall by the door"
    private val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    @After fun close() = runBlocking { app.records.close() }

    private fun id(n: Int) = "ef000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun row(kind: String, n: Int, fields: String) =
        RawRecord.read(space, kind, """{"id":"${id(n)}",$fields}""")
    private fun word(key: Int, vararg args: Any) = app.getString(key, *args)

    private fun enterFromMore(target: Int): List<RawRecord> {
        val records = listOf(
            row("wishes", 1, """"name":"Moon Fern""""),
            row("wishes", 2, """"name":"Blue Bell""""),
            row("orders", 3, """"orderedOn":"2026-03-15","sellerId":"${id(target)}","sellerName":"$sellerName""""),
            row("orderItems", 4, """"orderId":"${id(3)}","wishId":"${id(1)}","name":"Moon Fern""""),
            row("sellers", 5, """"deletedAt":"2026-03-16T12:00:00Z","mergedIntoId":"${id(7)}","name":"Old stall""""),
            row("sellers", 6, """"name":"$sellerName","notes":"Wrong notes""""),
            row("sellers", 7, """"name":"$sellerName","notes":"$targetNote""""),
        )
        ui.waitUntil(15_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            app.sync.state.value.active?.space == space
        }
        runBlocking { app.records.open().saveLocal(records) }
        ui.onNodeWithText(word(R.string.more)).performClick()
        ui.onNodeWithText(word(R.string.wishes_wishlist_title)).performScrollTo().performClick()
        ui.awaitNode(button and hasText(word(R.string.more)))
        ui.reachItem("open:${id(1)}", 15_000)
        return records
    }

    private fun search(): SemanticsNodeInteraction {
        ui.awaitNode(hasScrollToNodeAction())
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasSetTextAction())
        return ui.onNode(hasSetTextAction())
    }

    private fun openOrder() {
        ui.reachItem("open:${id(1)}", 15_000)
        ui.onNodeWithText(word(R.string.wishes_wish_on_order_from, sellerName)).performClick()
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h800dp", fontScale = 2f)
    fun aFilteredWishOpensTheExactSellerAndReturnsThroughTheOrderAtDoubleTextSize() {
        val before = enterFromMore(5)
        search().performTextReplacement("moon")
        openOrder()

        val title = word(R.string.orders_detail_title, sellerName)
        val link = hasText(title) and hasClickAction()
        ui.awaitNode(link)
        ui.onNode(link).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            .assert(button).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        assertEquals(word(R.string.wishes_wishlist_see_label, sellerName),
            ui.onNode(link).fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        // Inspect the letters, not the available width of the field.
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(title, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val text = layouts.single()
        assertTrue(text.lineCount > 0)
        assertFalse(text.didOverflowHeight)
        for (i in 0 until text.lineCount) {
            assertFalse(text.isLineEllipsized(i))
            assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
        ui.onNode(link).performClick()
        ui.awaitNode(hasText(targetNote, substring = true))
        ui.onNodeWithText(targetNote, substring = true).assertIsDisplayed()
        ui.onNodeWithText("Wrong notes", substring = true).assertDoesNotExist()
        ui.onNode(button and hasText(word(R.string.orders_form_the_order))).performScrollTo().performClick()
        ui.awaitNode(link)
        ui.onNode(button and hasText(word(R.string.wishes_wishlist_title))).performScrollTo().performClick()
        search().assert(hasText("moon"))
        val indexForKey = ui.onNode(hasScrollToNodeAction()).fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
        assertEquals(-1, indexForKey("open:${id(2)}"))
        search().performTextClearance()
        ui.reachItem("open:${id(2)}", 15_000)
        ui.onNodeWithText("Blue Bell").assertIsDisplayed()
        runBlocking { for (record in before) assertEquals(record, app.records.open().find(record.key)) }
    }

    @Test fun anOrderWithAMissingExplicitSellerIdHasAReadableTitleNotALinkToANamesake() {
        enterFromMore(9)
        openOrder()
        val title = hasText(word(R.string.orders_detail_title, sellerName))
        ui.awaitNode(title and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        ui.onNode(title and hasClickAction()).assertDoesNotExist()
        ui.onNode(button and hasText(word(R.string.wishes_wishlist_title))).performScrollTo().performClick()
        ui.reachItem("open:${id(1)}", 15_000)
        ui.onNodeWithText(word(R.string.wishes_wish_on_order_from, sellerName)).assertIsDisplayed()
    }
}
