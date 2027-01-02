package app.stikling.rooms

import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.core.storage.*
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], qualifiers="en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoomEntryAndMergeTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private val store=MemoryRecordStore()
    private val space=MainSpaces.collection
    private var wentBack=0
    private fun id(n:Int)="ac200000-0000-4000-8000-"+n.toString().padStart(12,'0')
    private fun room(n:Int,name:String,extra:String="")=RawRecord.read(space,"places","""{"id":"${id(n)}","name":"$name"$extra}""")
    private fun show(vararg rooms: RawRecord) {
        runBlocking { store.saveLocal(rooms.toList()) }
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            StiklingTheme {
                RoomsScreen(CollectionView(space),openStore={store}, language="en",onBack={wentBack++},backLabel=R.string.more,
                    access=RoomsAccess(ActiveRecords(),{true},{}),openPage={})
            }
        } }
    }
    private fun waitFor(m:SemanticsMatcher) {
        ui.waitUntil(15000){ui.onAllNodes(m).fetchSemanticsNodes().isNotEmpty()}
    }
    private fun tap(m:SemanticsMatcher) {
        waitFor(m)
        ui.onNode(m).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
    }
    @Test fun oneRoomOpensItsPageAndItsMenuCanAddAnotherRoom() {
        show(room(1,"Blue room"))
        tap(hasContentDescription("More about Blue room"))
        tap(hasText("Add a room") and hasClickAction())
        waitFor(hasSetTextAction())
        ui.onNode(hasSetTextAction()).performTextInput("Red room")
        tap(hasText("Save") and hasClickAction())
        waitFor(hasContentDescription("More about Red room"))
        val live=runBlocking { store.list(space,"places") }
        assertEquals(setOf("Blue room","Red room"), live.map{it.data.webField("name")!!.jsonPrimitive.content}.toSet())
    }

    @Test fun onlyRoomBackReturnsToTheCallerNotItsSkippedList() {
        show(room(1,"Blue room"))
        waitFor(hasContentDescription("More about Blue room"))
        tap(hasText("More") and hasClickAction())
        assertEquals(1,wentBack)
    }

    @Test fun mergeThroughTheRoomPageKeepsTheSurvivingLayoutAndFutureAnswers() {
        val source=room(1,"Blue room",""","windows":["South"],"sunHours":"OverFour","map":{"width":2.5,"surface":"wood"}""")
        val target=room(2,"Red room",""","Windows":["Future"],"FromWindow":"FutureDistance","map":{"Width":5.5}""")
        show(source,target)
        val row=hasText("Blue room") and hasClickAction()
        val list=ui.onNode(hasScrollToIndexAction())
        waitFor(hasText("Rooms") and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Heading))
        ui.waitUntil(15000){ui.onAllNodes(hasText("Map of the home") and hasClickAction()).fetchSemanticsNodes().isNotEmpty()}
        list.performScrollToNode(row);tap(row)
        tap(hasContentDescription("More about Blue room"))
        tap(hasText("Rename") and hasClickAction())
        ui.onNode(hasSetTextAction()).performTextReplacement("Red room")
        tap(hasText("Save") and hasClickAction())
        waitFor(hasText("Merge") and hasClickAction())
        assertEquals(target.json,runBlocking {store.find(target.key) }!!.json)
        tap(hasText("Merge") and hasClickAction())
        ui.waitUntil(15000) { runBlocking {store.find(source.key)}!!.isDeleted() }
        val kept=runBlocking {store.find(target.key)}!!.data
        assertEquals(JsonPrimitive(5.5),kept.webField("map")!!.jsonObject.webField("width"))
        assertEquals(JsonPrimitive("wood"),kept.webField("map")!!.jsonObject.webField("surface"))
        assertEquals(JsonPrimitive("FutureDistance"),kept.webField("fromWindow"))
        assertEquals(JsonArray(listOf(JsonPrimitive("Future"))),kept.webField("windows"))
    }
}
