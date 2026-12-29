package app.stikling.maps

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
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
    private fun session(owner:ActiveRecords=ActiveRecords())=MapsSession(store,owner,"en",{true},{},false,TimeZone.UTC,mapClock)
    private fun tap(t:String)=app.onNodeWithText(t).performScrollTo().performClick()
    private fun waitFor(t:String)=app.waitUntil(10000){app.onAllNodesWithText(t).fetchSemanticsNodes().isNotEmpty()}
    private fun sample(s:MapsSession)=runBlocking{store.saveLocal(listOf(mapRoom(1,"Hall",space=s.active.space),mapRoom(2,"Studio",space=s.active.space),
        RawRecord.read(s.active.space,"plants","""{"id":"${mid(9)}","nickname":"Fern","placeId":"${mid(1)}"}""")));s.book()}
    @Test fun movingAndTurningWithoutDraggingWorksAtDoubleFontSize() {
        val s=session();val book=sample(s);var finished=false
        app.activityRule.scenario.onActivity{it.setContent {StiklingTheme {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density,2f)){
                HomeArrangeView(s,book,{finished=true},{})
            }
        }}}
        waitFor("Arrange the home");tap("Turn");waitFor("Turn: 90°");tap("Save")
        app.waitUntil(10000){finished}
        val latest=runBlocking{s.book()};assertEquals(1,latest.home().first{it.at.id==mid(1)}.at.turn)
    }
    @Test fun cancellingDirtyRoomOrderDoesNotWrite() {
        val s=session();val book=sample(s);var finished=false
        app.activityRule.scenario.onActivity{it.setContent{StiklingTheme{HomeArrangeView(s,book,{finished=true},{})}}}
        waitFor("Turn");tap("Turn");tap("Back");waitFor("Go on without saving");tap("Go on without saving")
        app.waitUntil(10000){finished};assertEquals(0,runBlocking{s.book()}.home().first{it.at.id==mid(1)}.at.turn)
    }
    @Test fun viewerCanFindSubjectWithoutTouchingTheMapButCannotArrangeOrMove() {
        val s=session(ActiveRecords(Login("synthetic"),mid(10),mid(11),CollectionRole.Viewer));val book=sample(s)
        val room=book.place(mid(1))!!;var to:MapLink?=null
        app.activityRule.scenario.onActivity{it.setContent{StiklingTheme{RoomView(s,book,room,room.id,mid(9),null,{}, {link->to=link},{})}}}
        waitFor("Map of Hall");app.onNodeWithText("Arrange").assertDoesNotExist();app.onNodeWithText("Move").assertDoesNotExist()
        tap("Open plant");assertEquals(MapLink.Subject(mid(9),false),to)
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
