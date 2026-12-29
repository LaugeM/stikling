package app.stikling

import androidx.activity.compose.setContent
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.plants.OpenPages
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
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
    private val room = "abcdef00-1234-4567-89ab-000000000001"
    private val application get() = app.activity.application as StiklingApplication

    @Before
    fun seed() {
        runBlocking {
            application.records.open().saveLocal(listOf(
                RawRecord.read(MainSpaces.collection, "places", """{"id":"$room","name":"Living room"}""")))
        }
    }

    @After
    fun close() {
        runBlocking { application.records.close() }
    }

    private fun openPage(page: String, label: Int) {
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { OpenPages(application, CollectionView(), listOf(page), label) { } } }
        }
    }

    private fun shown(text: String) {
        app.waitUntil(20_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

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
    fun openPagesShowsTheReadingsScreen() {
        openPage("readings:$room", R.string.rooms_title)
        shown("Readings in Living room")
    }

    @Test
    fun openPagesShowsTheGrowLightsScreen() {
        openPage("lights:$room", R.string.rooms_title)
        shown("No grow light here.")
        app.onNodeWithText("Grow lights").assertExists()
    }

    @Test
    fun openPagesShowsTheShelfPhotosScreen() {
        openPage("shelf:", R.string.more)
        shown("Add a photo")
        app.onNodeWithText("Shelf photos").assertExists()
    }

    /** The way back from a room's readings says the room's name, and has to land on that room's page. */
    @Test
    fun fromTheRoomsInMoreTheWayBackFromReadingsIsTheRoomsPage() {
        var left = 0
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { RoomsWithPages(CollectionView()) { left++ } } }
        }
        shown("Living room")
        app.onNodeWithText("Add a room").assertExists()
        app.onNodeWithText("Living room").performClick()
        shown("About the room")
        app.onNodeWithText("About the room").performClick()
        shown("Readings")
        app.onNodeWithText("Readings").performScrollTo().performClick()
        shown("Readings in Living room")

        app.onNode(hasText("Living room") and hasClickAction()).performScrollTo().performClick()

        // The room's page as it was left, with the section about it still open, and not the list of rooms
        shown("About the room")
        shown("Grow lights")
        app.onNodeWithText("Add a room").assertDoesNotExist()
        assertEquals(0, left)
    }
}
