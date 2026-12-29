package app.stikling.readings

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.stikling.*
import app.stikling.core.storage.*
import app.stikling.shelves.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Calls the four entries directly. The shared menu is deliberately not changed by this package. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoomsScreenRouteTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    val app get()=ui.activity.application as StiklingApplication
    private val c=CollectionView(MainSpaces.collection)
    private fun id(n:Int)="a2000000-0000-4000-8000-"+n.toString().padStart(12,'0')
    private fun row(kind:String,n:Int,f:String)=RawRecord.read(c.space,kind,"{\"id\":\""+id(n)+"\","+f+"}")
    @Before fun initData(){runBlocking{
        app.records.open().saveLocal(listOf(row("places",1,"\"name\":\"Green room\""),
            row("growLights",2,"\"name\":\"Desk lamp\",\"placeId\":\""+id(1)+"\""),
            row("photos",3,"\"subjectType\":\"Place\",\"subjectId\":\""+id(1)+"\"")))
    }}
    @After fun close(){runBlocking{app.records.close()}}
    private fun shown(text:String){ui.waitUntil(20_000){ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()}}
    @Test fun readingsCanOpenAndCancelWithoutWriting() {
        ui.activityRule.scenario.onActivity{it.setContent{StiklingTheme{RoomReadingsScreen(c,id(1)){} } } }
        shown("Add a reading");ui.onNodeWithText("Add a reading").performClick();shown("Save")
        ui.onNodeWithText("Save").assertIsNotEnabled();ui.onNodeWithText("Cancel").performScrollTo().performClick();shown("Add a reading")
        runBlocking{Assert.assertTrue(app.records.open().list(c.space,"placeReadings").isEmpty())}
    }
    @Test fun lampShowsActualExistingRecordAndEditableForm() {
        ui.activityRule.scenario.onActivity{it.setContent{StiklingTheme{RoomGrowLightsScreen(c,id(1)){} } } }
        shown("Desk lamp");ui.onNodeWithText("Desk lamp").performClick();shown("Watts");ui.onNodeWithText("Desk lamp").assertExists()
    }
    @Test fun shelfTileOpensItsDetailWithTheRoomBacklink() {
        var opened=""
        ui.activityRule.scenario.onActivity{it.setContent{StiklingTheme{ShelfPhotosScreen(c,{}, { id,mark,room->
            Assert.assertFalse(mark);Assert.assertTrue(room);opened=id },id(1))}}}
        shown("None marked");ui.onNodeWithText("None marked").performScrollTo().performClick();Assert.assertEquals(id(3),opened)
        ui.activityRule.scenario.onActivity{it.setContent{StiklingTheme{ShelfPhotoScreen(c,opened,{}, {},fromRoom=true)}}}
        shown("Green room");ui.onNodeWithText("Mark plants").performScrollTo().performClick();shown("Which plant is it?")
    }
}
