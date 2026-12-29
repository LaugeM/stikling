package app.stikling.tags

import androidx.activity.compose.setContent
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stikling.CollectionView
import app.stikling.RecordsPage
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.pots.PotHelperApplication
import app.stikling.pots.PotRoleTest
import app.stikling.pots.PotViewerApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Uses the existing synthetic signed-in helper/viewer fixture; neither role can even open the store from Tags. */
abstract class TagsDeniedScreen : PotRoleTest() {
    @Test fun noMenuEntryOrTagDetailsEvenIfAnOldNavigationEntryOpens() {
        ui.onNodeWithText("More").performClick()
        ui.waitUntil(20_000) { ui.onAllNodesWithText("Settings").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Tags").assertDoesNotExist()
        val app = ui.activity.application as StiklingApplication
        val owner = runBlocking { app.sync.active() }
        assertFalse(owner.canEdit)
        var opened = false
        val model = TagsViewModel(app).also { m -> m.openStore = { opened = true; error("unauthorised read") } }
        ui.activityRule.scenario.onActivity { a -> a.setContent {
            StiklingTheme { RecordsPage(owner) { TagsScreen(CollectionView(owner.space), owner, {}, model) } }
        } }
        ui.onNodeWithText("Not available here").assertExists()
        ui.onNodeWithText("New tag").assertDoesNotExist()
        assertFalse(opened)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp", application = PotViewerApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TagsViewerScreenTest : TagsDeniedScreen()

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp", application = PotHelperApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TagsHelperScreenTest : TagsDeniedScreen()
