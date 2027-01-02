package app.stikling.maps

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.account.Login
import app.stikling.core.rooms.*
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoomRoundStartTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun finish()=runBlocking { (ui.activity.application as StiklingApplication).records.close() }
    private fun go(role:CollectionRole) {
        fun id(n:Int)="ac410000-0000-4000-8000-"+n.toString().padStart(12,'0')
        fun place(n:Int,name:String,parent:String?)=MapPlace(id(n),name,false,parent,false,JsonObject(emptyMap()))
        val room=place(1,"Trial room",null)
        val first=place(2,"A shelf",room.id); val last=place(3,"Z shelf",room.id)
        val book=MapBook(listOf(room),listOf(first,last),listOf(RoomMapItem(id(4),"Fern",first.id,false,"Plant"),
            RoomMapItem(id(5),"Ivy",last.id,false,"Plant")),emptyMap())
        val s=MapsSession(MemoryRecordStore(),ActiveRecords(login=Login("synthetic"),role=role),"en",{true},{},false,TimeZone.UTC,mapClock)
        val opened=mutableListOf<MapLink>()
        ui.activityRule.scenario.onActivity { activity -> activity.setContent { StiklingTheme {
            RoomView(s,book,room,last.id,null,null,{}, {opened.add(it)}, {})
        } } }
        fun tap(key:Int) {
            val match=hasText(ui.activity.getString(key)) and hasClickAction()
            ui.waitUntil(15_000){ ui.onAllNodes(match).fetchSemanticsNodes().size==1 }
            ui.onNode(match).performScrollTo().performClick()
        }
        tap(R.string.rooms_go_round);tap(R.string.map_go_round_from_here)
        assertEquals(listOf(MapLink.Round(room.id,null),MapLink.Round(room.id,last.id)),opened)
    }
    @Test fun helperCanChooseNormalOrFromTheOpenedSpot()=go(CollectionRole.Helper)
    @Test fun editorCanChooseNormalOrFromTheOpenedSpot()=go(CollectionRole.Editor)
}
