package app.stikling.search

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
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

/** Uses the shipped, offline Help paragraphs. No plant, account or service is needed to supply a result. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IndividualHelpAnswersTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @After fun closeStore() = runBlocking { (ui.activity.application as StiklingApplication).records.close() }

    @Test fun anEnglishGlobalHitOpensItsExpandedAnswerAndBackRestoresTheQuery() =
        openAndReturn("pink syngonium", "How do I keep a list of plants I want?", "Buying plants · The wishlist", "Search")

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun aDanishGlobalHitOpensItsExpandedAnswerAndBackRestoresTheQuery() =
        openAndReturn("lyserøde syngonium", "Hvordan laver jeg en liste over planter jeg gerne vil have?", "Køb af planter · Ønskelisten", "Søg")

    private fun openAndReturn(query: String, question: String, context: String, search: String) {
        ui.waitUntil("Search is available", 10_000) {
            ui.onAllNodesWithContentDescription(search).fetchSemanticsNodes().size == 1
        }
        ui.onNodeWithContentDescription(search).performClick()
        scrollTo("input")
        ui.onNode(hasSetTextAction()).performTextReplacement(query)
        scrollTo("help:answer:buying:wishlist")
        // TalkBack gets one actionable row with both the actual question and its heading.
        val row = hasText(question) and hasText(context) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val snippet = ui.onNode(row).fetchSemanticsNode().config[SemanticsProperties.Text]
            .single { it.text.contains(query, ignoreCase = true) }.text
        for (label in listOf(question, context, snippet)) checkLines(label)
        ui.onNode(row).assertHeightIsAtLeast(48.dp).performClick()
        val openAnswer = hasText(question) and SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse)
        ui.waitUntil("The requested individual answer is expanded", 10_000) {
            ui.onAllNodes(openAnswer).fetchSemanticsNodes().size == 1
        }
        // Real hardware Back, not a second search or an intermediate topic/Help landing page.
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        // The help rows are drawn even while the index loads. The list keeps its place only once it is ready, so
        // scrolling before then would be undone when the loaded list replaces the one that was waiting.
        ui.waitUntil("Back restores the selected search result", 10_000) {
            ui.onAllNodes(row).fetchSemanticsNodes().size == 1 &&
                ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
                    .fetchSemanticsNodes().isEmpty()
        }
        // Slower results can still move the list after Back, so scroll again until the field is there.
        ui.waitUntil("Back restores the query", 10_000) {
            scrollTo("input")
            ui.onAllNodes(hasSetTextAction() and hasText(query)).fetchSemanticsNodes().size == 1
        }
        ui.onNode(openAnswer).assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextReplacement("zzqxnoanswer")
        scrollTo("empty")
        waitFor(ui.activity.getString(R.string.search_nothing, "zzqxnoanswer"))
        ui.onNodeWithText(question).assertDoesNotExist()
    }

    private fun scrollTo(key: String) {
        val list = ui.onNode(hasScrollToIndexAction())
        ui.waitUntil("The search list has item " + key, 10_000) {
            runCatching { list.performScrollToKey(key) }.isSuccess
        }
    }

    private fun checkLines(label: String) {
        val layout = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
        val text = layout.single()
        assertFalse(label, text.didOverflowHeight)
        assertTrue(label, text.lineCount > 0)
        for (i in 0 until text.lineCount) {
            assertFalse(label, text.isLineEllipsized(i))
            assertTrue(label, text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
    }

    private fun waitFor(text: String) = ui.waitUntil("Shows " + text, 10_000) {
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
}
