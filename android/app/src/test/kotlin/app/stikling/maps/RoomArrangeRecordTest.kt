package app.stikling.maps

import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.core.rooms.*
import app.stikling.core.storage.*
import app.stikling.storage.contract.MemoryRecordStore
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoomArrangeRecordTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun finish()=runBlocking { (ui.activity.application as StiklingApplication).records.close() }
    private fun runEditor(pickKind:Boolean) {
        val store=MemoryRecordStore()
        val space=MainSpaces.collection
        val rid="ac440000-0000-4000-8000-000000000001";val sid="ac440000-0000-4000-8000-000000000002"
        val spot=RawRecord.read(space,"places","""{"id":"$sid","name":"Trial spot","roomId":"$rid","Map":{"Kind":"FutureFurniture","Wall":"FutureWall","fixture":{"n":3}}}""")
        val room=RawRecord.read(space,"places","""{"id":"$rid","name":"Trial room","map":{"width":4,"depth":3}}""")
        val s=MapsSession(store,ActiveRecords(),"en",{true},{},false,TimeZone.UTC,mapClock)
        val book=runBlocking {store.saveLocal(listOf(room,spot));s.book()}
        val p=book.rooms.single();val drawn=book.scene(p).spots.single()
        val closed=AtomicInteger()
        ui.activityRule.scenario.onActivity { activity -> activity.setContent { StiklingTheme {
            RoomArrangeView(s,book,p,if (pickKind) sid else null,{closed.incrementAndGet()},{})
        } } }
        fun tap(resource:Int) {
            val node=hasText(ui.activity.getString(resource)) and hasClickAction()
            ui.waitUntil(15_000){ui.onAllNodes(node).fetchSemanticsNodes().size==1}
            ui.onNode(node).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        }
        tap(if(pickKind) drawn.kind.caption else R.string.map_size_large)
        tap(R.string.rooms_save)
        ui.awaitUiSignal("Saved editor closed",15_000){closed.get()==1}
        val after=runBlocking{store.find(spot.key)}!!
        if(!pickKind) {
            assertEquals(spot.json,after.json)
            assertEquals(6.0,runBlocking{store.find(room.key)}!!.data.webField("map")!!.jsonObject.webField("width")!!.jsonPrimitive.double,.00001)
        } else {
            val map=after.data.webField("map")!!.jsonObject
            assertEquals(JsonPrimitive(drawn.kind.name),map.webField("kind"))
            assertEquals(JsonPrimitive("FutureWall"),map["Wall"])
            assertEquals(JsonPrimitive(3),map["fixture"]!!.jsonObject["n"])
        }
    }
    @Test fun savingOnlyRoomSizeThroughArrangeLeavesTheStoredRawSpotUnchanged()=runEditor(false)
    @Test fun choosingTheDrawnFallbackKindInTheEditorDoesNotReplaceTheStoredWall()=runEditor(true)
}
