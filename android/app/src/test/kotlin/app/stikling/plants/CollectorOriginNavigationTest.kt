package app.stikling.plants

import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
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
class CollectorOriginNavigationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After fun closeStore() = runBlocking { app.records.close() }

    @Test fun originLinkOpensAllStatusesIncludingSelfAndClearingTheCodeKeepsTheList() {
        val code = "X|9 / 8?"
        runBlocking { app.records.open().saveLocal(listOf(
            record("plants", """{"id":"${id(1)}","nickname":"Atlas","nameNote":"$code","raisedAs":"WildCollected","status":"Sold"}"""),
            record("plants", """{"id":"${id(2)}","nickname":"Bee","parentPlantId":"${id(1)}"}"""),
            record("plants", """{"id":"${id(3)}","nickname":"Cyra"}""")
        )) }
        fun await(text: String) = ui.waitUntil("Shows $text", 10_000) {
            ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        fun scrollTo(text: String) = ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(hasText(text))
        ui.onNodeWithText("Plants").performClick()
        await("Select")
        scrollTo("Bee")
        ui.onNodeWithText("Bee").performClick()
        await("From wild material, $code")
        ui.onNodeWithText("Same code as 1 other plant").performClick()
        val chip = ui.onNodeWithContentDescription("Code filter: $code")
        ui.waitUntil("Shows selected code", 10_000) { ui.onAllNodesWithContentDescription("Code filter: $code").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Share as text").assertDoesNotExist()
        scrollTo("Atlas")
        ui.onNodeWithText("Atlas").assertIsDisplayed()
        scrollTo("Bee")
        ui.onNodeWithText("Cyra").assertDoesNotExist()
        ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(hasContentDescription("Code filter: $code"))
        chip.performClick()
        scrollTo("Cyra")
        ui.onNodeWithText("Cyra").assertIsDisplayed()
    }

    @Test fun collectorCodeCanContainNavigationSeparatorsWithoutStartingAForm() {
        val code = " K|7?x:# ¼"
        val page = collectorCodePage(code)
        assertEquals("collector-code", page.substringBefore(':'))
        assertEquals(false, '|' in page)
        assertEquals(code, Uri.decode(page.substringAfter(':')))
    }
}
