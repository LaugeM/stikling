package app.stikling.maps

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.account.Login
import app.stikling.core.rooms.*
import app.stikling.core.edits.EditUnit
import kotlinx.serialization.json.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** No gesture or taps on drawing coordinates: these are also the navigable spoken controls. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="en-rGB-w640dp-h360dp-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MapsScreenTest {
    @get:Rule val app=createAndroidComposeRule<MainActivity>()
    val store=MemoryRecordStore()
    @After fun close()=runBlocking{(RuntimeEnvironment.getApplication() as StiklingApplication).records.close()}
    private fun session(owner: ActiveRecords = ActiveRecords(), saved: () -> Unit = {}) =
        MapsSession(store, owner, "en", { true }, saved, false, TimeZone.UTC, mapClock)

    private val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    private fun button(label: String) = hasText(label) and hasClickAction()
    private fun tap(t: String) = app.onNode(button(t)).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
    private fun waitFor(t: String) = app.waitUntil(10000) { app.onAllNodesWithText(t).fetchSemanticsNodes().isNotEmpty() }
    private fun headingOnScreen(t: String) {
        val wanted = hasText(t) and heading
        app.waitUntil(10000) { app.onAllNodes(wanted).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(wanted).performScrollTo().assertIsDisplayed()
    }
    private fun sample(s:MapsSession)=runBlocking{store.saveLocal(listOf(mapRoom(1,"Hall",space=s.active.space),mapRoom(2,"Studio",space=s.active.space),
        RawRecord.read(s.active.space,"plants","""{"id":"${mid(9)}","nickname":"Fern","placeId":"${mid(1)}"}""")));s.book()}

    private fun showEditor(s: MapsSession, book: MapBook) {
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    var editing by remember { mutableStateOf(true) }
                    if (editing) HomeArrangeView(s, book, { editing = false }, {})
                    else HomeView(s.active, book, back = {}, open = {})
                }
            }
        }
        // Under Robolectric the main looper is paused. Synchronize on the actual
        // installed composition, not a local Boolean changed by a pending callback.
        app.settle()
        headingOnScreen(text(R.string.map_home_edit_title))
    }

    private fun text(id: Int, vararg args: Any) = app.activity.getString(id, *args)

    private fun orientationShouldRead(degrees: Int) {
        // At double text the announcement can be outside the visible viewport.
        // Scroll the status itself into view and assert its *whole* value.
        val expected = text(R.string.map_home_step, degrees)
        app.onNodeWithText(expected).performScrollTo().assertIsDisplayed().assertTextEquals(expected)
    }

    private fun moveAndTurn(orientation: Int) {
        // Configure the actual window, font resolver and dialog in Robolectric,
        // not just a synthetic LocalDensity inside the page content.
        assertEquals(2f, app.activity.resources.configuration.fontScale, .001f)
        assertEquals(orientation, app.activity.resources.configuration.orientation)
        val saves = AtomicInteger()
        val s = session(saved = { saves.incrementAndGet() })
        val book = sample(s)
        val before = book.home().associate { it.at.id to it.at }
        val hall = mid(1)
        val studio = mid(2)
        assertEquals(0, before.getValue(hall).turn)
        assertEquals(0, before.getValue(hall).row)
        assertEquals(1, before.getValue(studio).row)
        showEditor(s, book)
        tap("Hall")
        orientationShouldRead(0)
        tap(text(R.string.map_nudge_closer))
        app.onNodeWithText(text(R.string.map_home_where, 1, 1, 2, 2))
            .performScrollTo().assertIsDisplayed()
        tap(text(R.string.map_turn))
        orientationShouldRead(90)
        tap(text(R.string.rooms_save))
        headingOnScreen(text(R.string.map_home_title))
        assertEquals(1, saves.get())
        val latest = runBlocking { s.book() }.home().associate { it.at.id to it.at }
        assertEquals(RoomPosition(hall, 0, 1, 1), latest.getValue(hall))
        assertEquals(RoomPosition(studio, 0, 0, 0), latest.getValue(studio))
    }

    @Test @Config(qualifiers = "en-rGB-w640dp-h360dp-land", fontScale = 2f)
    fun movingAndTurningWithoutDraggingWorksAtDoubleFontSize() = moveAndTurn(Configuration.ORIENTATION_LANDSCAPE)

    @Test @Config(qualifiers = "en-rGB-w360dp-h640dp-port", fontScale = 2f)
    fun movingAndTurningWithoutDraggingWorksAtDoubleFontSizeInPortrait() = moveAndTurn(Configuration.ORIENTATION_PORTRAIT)

    @Test @Config(qualifiers = "da-rDK-w640dp-h360dp-land", fontScale = 2f)
    fun danishMoveAndTurnAtDoubleFontSize() = moveAndTurn(Configuration.ORIENTATION_LANDSCAPE)

    @Test @Config(qualifiers = "en-rGB-w640dp-h360dp-land", fontScale = 2f)
    fun cancellingDirtyRoomOrderDoesNotWrite() {
        val saves = AtomicInteger()
        val s = session(saved = { saves.incrementAndGet() })
        val book = sample(s)
        fun records() = runBlocking { store.list(s.active.space, "places").associate { it.key to it.json } }
        val before = records()
        showEditor(s, book)
        tap("Hall")
        tap(text(R.string.map_turn))
        orientationShouldRead(90)
        tap(text(R.string.map_home_title))
        // The confirmation is in its own window, not in the page we just scrolled.
        val discard = button(text(R.string.map_home_go_without_saving)) and hasAnyAncestor(isDialog())
        app.waitUntil(10000) { app.onAllNodes(discard).fetchSemanticsNodes().isNotEmpty() }
        app.onNode(discard).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        headingOnScreen(text(R.string.map_home_title))
        assertEquals(0, saves.get())
        assertEquals(before, records())
        assertEquals(0, runBlocking { s.book() }.home().first { it.at.id == mid(1) }.at.turn)
    }
    @Test @Config(qualifiers = "da-rDK-w360dp-h640dp-port", fontScale = 2f)
    fun backFromTheHomeMapUsesItsActualOpeningPage() {
        val s = session()
        val book = sample(s)
        val backs = AtomicInteger()
        val more = text(R.string.more)
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalMapParentLabel provides more) {
                        HomeView(s.active, book, back = { backs.incrementAndGet() }, open = {})
                    }
                }
            }
        }
        headingOnScreen(text(R.string.map_home_title))
        val back = app.onNode(button(more))
        back.performScrollTo().assertIsDisplayed().assertTextEquals(more)
        app.onNodeWithContentDescription(text(R.string.back)).assertDoesNotExist()
        back.performClick()
        assertEquals(1, backs.get())
    }

    @Test fun viewerCanFindSubjectWithoutTouchingTheMapButCannotArrangeOrMove() {
        val s=session(ActiveRecords(Login("synthetic"),mid(10),mid(11),CollectionRole.Viewer));val book=sample(s)
        val room=book.place(mid(1))!!;var to:MapLink?=null
        app.activityRule.scenario.onActivity{it.setContent{StiklingTheme{RoomView(s,book,room,room.id,mid(9),null,{}, {link->to=link},{})}}}
        waitFor("Map of Hall");app.onNodeWithText("Arrange").assertDoesNotExist();app.onNodeWithText("Move").assertDoesNotExist()
        tap("Open plant");assertEquals(MapLink.Subject(mid(9),false),to)
    }

    /** A helper may read the entire map, but the native round also changes put-offs (editor only). */
    @Test fun helperCanOpenThePlantButHasNeitherMapEditingNorFullRound() {
        val s = session(ActiveRecords(Login("synthetic"), mid(10), mid(11), CollectionRole.Helper))
        val book = sample(s)
        val room = book.place(mid(1))!!
        var destination: MapLink? = null
        app.activityRule.scenario.onActivity { activity -> activity.setContent {
            StiklingTheme { RoomView(s, book, room, room.id, mid(9), null, {}, { destination = it }, {}) }
        } }
        headingOnScreen("Map of Hall")
        app.onNodeWithText(text(R.string.map_arrange)).assertDoesNotExist()
        app.onNodeWithText(text(R.string.map_go_round_from_here)).assertDoesNotExist()
        tap(text(R.string.map_open_plant))
        assertEquals(MapLink.Subject(mid(9), false), destination)
    }

    @Test fun emptyHomeShowsRoomCreationOnlyToEditorAndOwner() {
        val owners=listOf(ActiveRecords(),ActiveRecords(Login("synthetic"),mid(10),mid(11),CollectionRole.Editor),
            ActiveRecords(Login("synthetic"),mid(10),mid(11),CollectionRole.Helper),ActiveRecords(Login("synthetic"),mid(10),mid(11),CollectionRole.Viewer))
        val empty=MapBook(emptyList(),emptyList(),emptyList(),emptyMap())
        val res=(RuntimeEnvironment.getApplication() as StiklingApplication).resources
        for(owner in owners){
            app.activityRule.scenario.onActivity{it.setContent{StiklingTheme{HomeView(owner,empty,back={},open={})}}}
            waitFor(res.getString(R.string.map_home_no_rooms))
            if(owner.canEdit)app.onNodeWithText(res.getString(R.string.map_home_add_rooms)).assertExists()
            else app.onNodeWithText(res.getString(R.string.map_home_add_rooms)).assertDoesNotExist()
        }
    }

    @Test fun sameNumbersHaveDifferentSpokenWidthAndDepthLabels() {
        val res=(RuntimeEnvironment.getApplication() as StiklingApplication).resources
        val words=MapConflictWords(res,"Hall",false,"en","Changed")
        val width=EditUnit(listOf("width"));val depth=EditUnit(listOf("depth"))
        val values=buildJsonObject{put("width",5);put("depth",5)}
        assertEquals("Hall: Width (m)",words.heading(width))
        assertEquals("Hall: Depth (m)",words.heading(depth))
        assertTrue(words.value(width,values).contains("Width"));assertTrue(words.value(depth,values).contains("Depth"))
        assertNotEquals(words.value(width,values),words.value(depth,values))
    }
}
