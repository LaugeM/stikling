package app.stikling.catalogue

import androidx.compose.ui.test.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FeedListShortcutsTest : GardenUiHarness() {
    @Test fun emptyFeedListCanOpenProductsDirectly() {
        var opened = false
        show { FeedsScreen(it, {}, { opened = true }) }
        waitFor("Add your products first")
        rule.onNodeWithText("Add your products first").performScrollTo().performClick()
        rule.runOnIdle { assertTrue(opened) }
    }

    @Test fun mixedACanOnlyOpensTheMeasureSheet() {
        add("feeds", "Sample feed")
        show { FeedsScreen(it, {}, {}) }
        waitFor("Mixed a can"); rule.onNodeWithText("Mixed a can").performScrollTo().performClick()
        waitFor("Save")
        rule.onNode(hasSetTextAction()).assertExists()
        assertTrue(runBlocking { app.records.open().list(space, "feedMixings").isEmpty() })
    }
}
