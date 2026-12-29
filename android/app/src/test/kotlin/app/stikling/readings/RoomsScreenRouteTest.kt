package app.stikling.readings

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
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

    /** Check the unmerged, rendered caption and the merged, spoken button separately. */
    private fun expectBack(caption:String):SemanticsNodeInteraction {
        val spoken=ui.activity.getString(R.string.r7_back)
        val match=hasText(spoken) and hasClickAction()
        ui.onAllNodesWithText(spoken).assertCountEquals(1)
        ui.onAllNodes(match).assertCountEquals(1)
        val button=ui.onNode(match)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Text,listOf(AnnotatedString(spoken))))
        ui.onNode(hasText(caption) and hasAnyAncestor(hasClickAction()),useUnmergedTree=true).assertExists()
        ui.onAllNodes(hasText(caption) and hasClickAction()).assertCountEquals(0)
        return button
    }

    private fun assertShelfBackLabelsAndRoutes() {
        var exited=0
        ui.activityRule.scenario.onActivity{it.setContent{StiklingTheme{
            ShelfPhotosScreen(c,{exited++},{_,_,_->})
        }}}
        val more=ui.activity.getString(R.string.more)
        val add=ui.activity.getString(R.string.shelf_photos_add_photo)
        val list=ui.activity.getString(R.string.shelf_photos_list_title)
        shown(add)
        expectBack(more).assertExists()
        ui.onNodeWithText(add).performScrollTo().performClick()
        shown(ui.activity.getString(R.string.shelf_photos_add_place_hint))
        expectBack(list).performScrollTo().performClick()
        shown(add)
        Assert.assertEquals(0,exited)
        expectBack(more).performScrollTo().performClick()
        Assert.assertEquals(1,exited)
    }

    @Test
    @Config(qualifiers="da-rDK-w320dp-h640dp", fontScale=2.0f)
    fun shelfDraftReturnsToItsListAndOnlyTheListReturnsToMore() {
        assertShelfBackLabelsAndRoutes()
    }

    @Test
    @Config(qualifiers="en-rGB-w320dp-h640dp", fontScale=2.0f)
    fun shelfDraftReturnsToItsListAndOnlyTheListReturnsToMoreInEnglish() {
        assertShelfBackLabelsAndRoutes()
    }

    @Test
    @Config(qualifiers="en-rGB-w320dp-h640dp", fontScale=2.0f)
    fun longRoomNameWrapsOnTheBackButtonAndKeepsItsAction() {
        val name="The long south-facing window at the end of the conservatory"
        runBlocking{app.records.open().saveLocal(listOf(row("places",7,"\"name\":\"$name\"")))}
        var exited=0
        ui.activityRule.scenario.onActivity{it.setContent{StiklingTheme{
            RoomGrowLightsScreen(c,id(7)){exited++}
        }}}
        ui.waitUntil(20_000){ui.onAllNodesWithText(name,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
        val button=expectBack(name)
        button.performScrollTo().assertHeightIsAtLeast(48.dp)
        val results=mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(name,useUnmergedTree=true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        Assert.assertTrue(results.single().lineCount>1)
        Assert.assertFalse(results.single().hasVisualOverflow)
        button.performClick()
        Assert.assertEquals(1,exited)
    }

    /** With a lamp present and no latitude in personal settings, the visual introduction still exists. */
    private fun assertLampIntroWithoutNewSpokenContent() {
        ui.activityRule.scenario.onActivity{it.setContent{StiklingTheme{
            RoomGrowLightsScreen(c,id(1)){}
        }}}
        shown("Desk lamp")
        val intro=ui.activity.getString(R.string.r7_lampsintro)
        ui.onNodeWithText(intro,useUnmergedTree=true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(intro).assertDoesNotExist()
    }

    @Test fun lampIntroIsVisibleWithoutLatitude() { assertLampIntroWithoutNewSpokenContent() }

    @Test
    @Config(qualifiers="da-rDK-w320dp-h640dp",fontScale=2.0f)
    fun lampIntroIsVisibleWithoutLatitudeInDanish() { assertLampIntroWithoutNewSpokenContent() }

}
