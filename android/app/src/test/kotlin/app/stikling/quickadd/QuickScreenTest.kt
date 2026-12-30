package app.stikling.quickadd

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuickScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val application get() = app.activity.application as StiklingApplication
    @After fun close() = runBlocking { application.records.close() }

    @Test fun editingTheListAndRemovingOneRowChangesTheCount() {
        val view = CollectionView()
        application.collectionView.value = view
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { QuickAddScreen(view, R.string.more, {}, {}) } }
        }
        fun wait(label: String) = app.waitUntil(15000) { app.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        wait("Add plants")
        app.onNodeWithText("Add plants").assertIsNotEnabled()
        app.onAllNodes(hasSetTextAction())[0].performTextInput("Minty One, Minty Two")
        wait("Add 2 plants")
        app.onNodeWithText("Remove Minty One").performScrollTo().performClick()
        wait("Add 1 plant")
        app.onNodeWithText("Remove Minty Two").assertExists()
    }
}
