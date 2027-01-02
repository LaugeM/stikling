package app.stikling

import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.material3.Text
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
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

    /** The overview intentionally redirects when there is only one room. These journeys start on the list. */
    private fun keepRoomList() = runBlocking {
        application.records.open().saveLocal(listOf(RawRecord.read(MainSpaces.collection, "places",
            """{"id":"abcdef00-1234-4567-89ab-000000000099","name":"Reading room"}""")))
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
        keepRoomList()
        var left = 0
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { RoomsWithPages(CollectionView()) { left++ } } }
        }
        shown("Add a room")
        app.onNodeWithText("Add a room").assertExists()
        app.reachItem("room:$room", 20_000)
        tap("Living room")
        app.reachItem("about",20_000)
        app.onNodeWithText("About the room").performClick()
        app.reachItem("about-content",20_000)
        shown(app.activity.getString(R.string.room_readings_readings_hint, "Living room"))
        shown("Readings")
        app.onNodeWithText("Readings").performScrollTo().performClick()
        shown("Readings in Living room")

        app.onNode(hasText("Living room") and hasClickAction()).performScrollTo().performClick()

        // The room's page as it was left, with the section about it still open, and not the list of rooms
        app.reachItem("about",20_000)
        shown("About the room")
        app.reachItem("about-content",20_000)
        shown("Grow lights")
        app.onNodeWithText("Add a room").assertDoesNotExist()
        assertEquals(0, left)
    }

    @Test
    fun roomInMoreOpensThePlantAndCuttingSeparatelyAndRemembersShowAllOnBackAndRestart() {
        keepRoomList()
        fun id(n: Int) = "c0000000-0000-4000-8000-" + n.toString().padStart(12, '0')
        runBlocking {
            val six = (1..6).map { n -> RawRecord.read(MainSpaces.collection, "plants",
                """{"id":"${id(n)}","nickname":"Plant $n","placeId":"$room"}""") }
            val cutting = RawRecord.read(MainSpaces.collection, "propagations",
                """{"id":"${id(1)}","nickname":"Green cutting","startedOn":"2026-03-01","placeId":"$room"}""")
            application.records.open().saveLocal(six + cutting)
        }
        fun tapCard(text: String) {
            app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
            app.onNode(hasText(text) and hasClickAction()).performClick()
        }
        fun back() = app.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        val restart = Restart(app)
        restart.show { RoomsWithPages(CollectionView()) {} }
        app.reachItem("room:$room", 20_000)
        tap("Living room")
        app.reachItem("$room:plant:"+id(1),20_000)
        shown("Plant 1")
        tapCard("Plant 1")
        shown("About this plant")
        back()
        shown("Plant 1")
        tapCard("Show all 7")
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Green cutting"))
        app.onNode(hasText("Green cutting") and hasText("Started") and hasClickAction()).performClick()
        // The name is shared between the row and its page: check the profile's back button too.
        shown("Rooms")
        shown("Green cutting")
        back()
        shown("Green cutting")
        restart.now()
        shown("Green cutting")
        tapCard("Green cutting")
        shown("Rooms")
        shown("Green cutting")
    }

    @Test
    fun fromMoreARoundOfASingleSpotReturnsToThatSpotAfterRecreation() {
        val shelf = "abcdef00-1234-4567-89ab-000000000003"
        val fern = "abcdef00-1234-4567-89ab-000000000004"
        runBlocking {
            application.records.open().saveLocal(listOf(
                RawRecord.read(MainSpaces.collection, "places", """{"id":"$shelf","roomId":"$room","name":"Sill"}"""),
                RawRecord.read(MainSpaces.collection, "plants", """{"id":"$fern","placeId":"$shelf","nickname":"Small fern"}"""),
                RawRecord.read(MainSpaces.collection, "propagations", """{"id":"$fern","placeId":"$shelf","nickname":"Sill cutting"}"""),
                RawRecord.read(MainSpaces.collection, "plants", """{"id":"abcdef00-1234-4567-89ab-000000000005","placeId":"$room","nickname":"Fern on the floor"}"""),
            ))
        }
        // A round card combines its name and care into one screen-reader description.
        fun shownCard(name: String) = app.waitUntil(20_000) {
            app.onAllNodes(hasContentDescription(name, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        // Keep the activity shell: this exercises the actual round launcher, not a callback spy.
        shown("More")
        app.onNodeWithText("More").performClick()
        tap("Rooms")
        app.reachItem("spot:$shelf", 10_000)
        tap("Sill")
        tap("Go round")
        shown("1 of 2")
        shownCard("Small fern")
        app.onNode(hasContentDescription("Fern on the floor", substring = true)).assertDoesNotExist()
        tap("Skip")
        shown("2 of 2")
        shownCard("Sill cutting")
        app.activityRule.scenario.recreate()
        shown("2 of 2")
        shownCard("Sill cutting")
        app.onNodeWithContentDescription("Back to Living room / Sill").performClick()
        shown("About the spot")
        shown("Small fern")
        app.onNodeWithText("Fern on the floor").assertDoesNotExist()
    }

    private fun tap(text: String) {
        shown(text)
        app.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    }

    @Test
    fun aSingleRoomReplacesTheHomeMapAndBackLeavesForMoreOnce() {
        val stack = MoreStack().apply { push(HomeMapDestination) }
        assertEquals(HomeMapDestination, restore(stack).current)
        val rooms = moreEntries.filter { it.group == MoreGroup.Rooms }
        val index = rooms.indexOfFirst { it.page?.invoke() == HomeMapDestination }
        assertEquals(MoreDestination.Rooms, rooms[index - 1].page?.invoke())
        assertEquals(ShelfPhotosDestination, rooms[index + 1].page?.invoke())
        assertEquals(false, rooms[index].editorOnly)
        assertEquals(false, rooms[index].logOnly)
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    var closed by rememberSaveable { mutableStateOf(false) }
                    if (closed) Text("Returned to More") else HomeMapDestination.Content(MorePageContext(
                        CollectionView(), ActiveRecords(), { closed = true }, {}, null, 0, {}, {}))
                }
            }
        }
        shown("Map of Living room")
        tap("More")
        shown("Returned to More")
        app.onNodeWithText("Map of the home").assertDoesNotExist()
    }

    @Test
    fun roomMapEditorReturnsToMapThenToTheExpandedRoomWithItsOtherTools() {
        keepRoomList()
        var left = 0
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { RoomsWithPages(CollectionView()) { left++ } } }
        }
        app.reachItem("room:$room", 20_000)
        tap("Living room")
        app.reachItem("about", 20_000)
        tap("About the room")
        app.reachItem("about-content",20_000)
        shown("Grow lights")
        app.reachItem("room-map",20_000)
        tap("Map of the room")
        shown("Map of Living room")
        tap("Arrange")
        shown("Arrange Living room")
        tap("Map of Living room")
        shown("Colours")
        tap("Living room")
        app.reachItem("about",20_000)
        shown("About the room")
        app.reachItem("about-content",20_000)
        shown("Readings")
        shown("Grow lights")
        shown("Shelf photos")
        app.onNodeWithText("Add a room").assertDoesNotExist()
        assertEquals(0, left)
    }

    @Test
    fun addingASecondRoomFromTheAutoOpenedFirstReturnsToTheOverview() {
        var exited=0
        val restart=Restart(app)
        restart.show { RoomsWithPages(CollectionView()) { exited++ } }
        val firstMenu=hasContentDescription("More about Living room")
        app.awaitNode(firstMenu)
        app.onNode(firstMenu).performClick()
        tap("Add a room")
        val input=hasSetTextAction() and hasText("New room")
        app.awaitNode(input)
        app.onNode(input).performTextInput("Nursery")
        tap("Save")
        val newMenu=hasContentDescription("More about Nursery")
        app.awaitNode(newMenu)
        restart.now()
        app.awaitNode(newMenu)
        tap("Rooms")
        app.awaitNode(hasText("Add a room") and hasClickAction())
        app.reachItem("room:$room",20_000)
        app.awaitNode(hasText("Living room") and hasClickAction())
        val added=runBlocking { application.records.open().list(MainSpaces.collection,"places").single { it.key.id != room }.key.id }
        app.reachItem("room:$added",20_000)
        app.awaitNode(hasText("Nursery") and hasClickAction())
        assertEquals(0,exited)
    }

    @Test
    fun twoRoomsHaveAHomeEditorWhichReturnsToTheSameHomeAndTheRoomList() {
        runBlocking {
            application.records.open().saveLocal(listOf(RawRecord.read(MainSpaces.collection, "places",
                """{"id":"abcdef00-1234-4567-89ab-000000000002","name":"Hall"}""")))
        }
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { RoomsWithPages(CollectionView()) { } } }
        }
        shown("Add a room")
        tap("Map of the home")
        tap("Arrange the home")
        shown("Arrange the home")
        tap("Map of the home")
        shown("Arrange the home")
        tap("Rooms")
        shown("Add a room")
        shown("Map of the home")
    }
}
