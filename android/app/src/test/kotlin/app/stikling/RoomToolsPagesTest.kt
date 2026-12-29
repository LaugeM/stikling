package app.stikling

import androidx.activity.compose.setContent
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.plants.OpenPages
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
class RoomToolsPagesTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private fun restore(stack: MoreStack): MoreStack = with(MoreStack.saver) {
        val saved = checkNotNull(SaverScope { true }.save(stack))
        checkNotNull(restore(saved))
    }

    @Test
    fun shelfPhotosDestinationSurvivesSavingAndRestoring() {
        val stack = MoreStack()
        stack.push(ShelfPhotosDestination)
        val restored = restore(stack)
        assertEquals(ShelfPhotosDestination, restored.current)
    }

    @Test
    fun roomToolDestinationSurvivesSavingAndRestoring() {
        val stack = MoreStack()
        stack.push(RoomToolDestination("readings:abcdef00-1234-4567-89ab-000000000001"))
        val restored = restore(stack)
        assertEquals(RoomToolDestination("readings:abcdef00-1234-4567-89ab-000000000001"), restored.current)
    }

    @Test
    fun openPagesShowsTheReadingsScreen() {
        val space = RecordSpace(RecordOwner.Collection, "collection")
        val view = CollectionView(space)
        val application = app.activity.application as StiklingApplication
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    OpenPages(application, view, listOf("readings:abcdef00-1234-4567-89ab-000000000001"),
                        R.string.rooms_title) { }
                }
            }
        }
        app.waitUntil(10_000) {
            app.onAllNodesWithText("Readings in ").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun openPagesShowsTheGrowLightsScreen() {
        val space = RecordSpace(RecordOwner.Collection, "collection")
        val view = CollectionView(space)
        val application = app.activity.application as StiklingApplication
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    OpenPages(application, view, listOf("lights:abcdef00-1234-4567-89ab-000000000001"),
                        R.string.rooms_title) { }
                }
            }
        }
        app.waitUntil(10_000) {
            app.onAllNodesWithText("Grow lights").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun openPagesShowsTheShelfPhotosScreen() {
        val space = RecordSpace(RecordOwner.Collection, "collection")
        val view = CollectionView(space)
        val application = app.activity.application as StiklingApplication
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    OpenPages(application, view, listOf("shelf:"), R.string.more) { }
                }
            }
        }
        app.waitUntil(10_000) {
            app.onAllNodesWithText("Shelf photos").fetchSemanticsNodes().isNotEmpty()
        }
    }
}
