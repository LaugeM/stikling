package app.stikling.tidy

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.core.tidy.TidyRemoval
import app.stikling.core.tidy.TidyRemovalKind
import app.stikling.core.tidy.TidyItem
import app.stikling.core.tidy.TidyReport
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TidyAppearanceTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val empty = TidyReport(emptyList(), emptyList(), emptyList(), emptyList(),
        emptyList(), emptyList(), emptyList(), emptyList())

    private fun show(report: TidyReport, parent: Int = R.string.settings,
        back: () -> Unit = {}, open: (String) -> Unit = {},
        removals: Map<TidyRemoval, TidyChoice> = emptyMap(),
        remove: suspend (TidyChoice) -> TidyOutcome = { error("Neither reading nor navigating should remove anything") },
    ) {
        val data = TidySnapshot(report, removals, emptyMap())
        app.activityRule.scenario.onActivity { activity -> activity.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2f)) {
                StiklingTheme {
                    TidyBody("synthetic", data, false, {}, back, {}, open, remove,
                        { error("Neither reading nor navigating should dismiss anything") }, parent)
                }
            }
        } }
    }

    private fun buttonWithOnlySpokenText(text: String) = hasClickAction() and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and
        SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(text)))

    @Test fun settingsShowsAndSpeaksTheSameParentAndAddsNoSpeechToAnEmptyReport() {
        val backs = AtomicInteger()
        show(empty, back = { backs.incrementAndGet() })
        app.onNode(buttonWithOnlySpokenText("Settings")).assertIsEnabled().performClick()
        assertEquals(1, backs.get())
        val intro = app.activity.getString(R.string.tidy_up_intro)
        app.onAllNodesWithText(intro).assertCountEquals(0)
        app.onNodeWithText(intro, useUnmergedTree = true).assertExists()
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Recently removed"))
        app.onNode(buttonWithOnlySpokenText("Recently removed")).assertIsEnabled()
    }

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp")
    fun aDirectMoreEntryShowsAndSpeaksMereAndKeepsTheBackAction() {
        val backs = AtomicInteger()
        show(empty, R.string.more, { backs.incrementAndGet() })
        app.onNodeWithText("Mere", useUnmergedTree = true).assertIsDisplayed()
        app.onAllNodesWithText("Indstillinger").assertCountEquals(0)
        app.onNode(buttonWithOnlySpokenText("Mere")).assertIsEnabled().performClick()
        assertEquals(1, backs.get())
    }

    @Test fun aSaveInFlightLeavesTheRealBackAndPrimaryActionsDisabled() {
        val choice = TidyChoice(TidyRemovalKind.Product, "abcdef00-1234-4567-89ab-000000000001", "Leaf food", "synthetic")
        val calls = AtomicInteger()
        val backs = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        show(empty.copy(unusedProducts = listOf(TidyItem(choice.item, choice.label))), back = { backs.incrementAndGet() },
            removals = mapOf(choice.removal to choice), remove = {
                assertEquals(choice, it); calls.incrementAndGet(); gate.await(); TidyOutcome.Removed
            })
        fun find(matcher: SemanticsMatcher): SemanticsNodeInteraction {
            app.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)
            return app.onNode(matcher)
        }
        try {
            find(hasContentDescription("Remove Leaf food")).performClick()
            find(hasText("Yes, remove")).performClick()
            find(buttonWithOnlySpokenText("Settings")).assertIsNotEnabled().performTouchInput { click() }
            find(buttonWithOnlySpokenText("Recently removed")).assertIsNotEnabled()
            assertEquals(1, calls.get())
            assertEquals(0, backs.get())
        } finally { gate.complete(Unit) }
        find(hasText("Removed Leaf food.")).assertIsDisplayed()
        find(buttonWithOnlySpokenText("Settings")).assertIsEnabled().performClick()
        assertEquals(1, backs.get())
    }

    @Test fun aLongPlantNameWrapsAtDoubleSizeAndOpensTheSameRecord() {
        val name = "Fern with a long individual name and leaves from the greenhouse"
        var opened = ""
        show(empty.copy(noGenus = listOf(TidyItem("p1", name))), open = { opened = it })
        val intro = app.activity.getString(R.string.tidy_up_intro)
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(intro))
        app.onAllNodesWithText(intro).assertCountEquals(1)
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(name))
        app.onNodeWithText(name, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get ->
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(get(layouts))
            assertTrue(layouts.single().lineCount > 1)
            assertFalse(layouts.single().hasVisualOverflow)
        }
        app.onNode(buttonWithOnlySpokenText(name)).performClick()
        assertEquals("plant:p1", opened)
    }
}
