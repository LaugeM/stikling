package app.stikling.shelves

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.key.Key
import app.stikling.CollectionView
import app.stikling.plants.OpenPages
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.core.storage.*
import kotlinx.coroutines.runBlocking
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
class ShelfRoomAndKeysTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private val app get()=ui.activity.application as StiklingApplication
    private fun id(n:Int)="ac420000-0000-4000-8000-"+n.toString().padStart(12,'0')
    private fun row(kind:String,n:Int,body:JsonObjectBuilder.()->Unit) =
        RawRecord.read(MainSpaces.collection,kind,buildJsonObject { put("id",id(n));body() }.toString())
    private fun seed(onSpot:Boolean=false) { runBlocking {
        app.records.open().saveLocal(listOf(row("places",1){put("name","Trial room")},
            row("places",2){put("name","Trial shelf");put("roomId",id(1))},
            row("photos",3){put("subjectType","Place");put("subjectId",id(if(onSpot)2 else 1));put("takenAt","2026-03-01T10:00:00Z")},
            row("plants",4){put("nickname","Marked fern");put("placeId",id(1))},
            row("plants",5){put("nickname","Not marked");put("placeId",id(1))},
            row("photoMarks",6){put("subjectType","Plant");put("subjectId",id(4));put("photoId",id(3));put("x",.3);put("y",.4)}))
    } }
    @After fun finish()=runBlocking{app.records.close()}
    private fun see(m:SemanticsMatcher) {
        ui.waitUntil(20_000){ui.onAllNodes(m).fetchSemanticsNodes().isNotEmpty()}
    }
    private fun button(key:Int)=hasText(app.getString(key)) and hasClickAction()
    private fun tap(m:SemanticsMatcher){see(m);ui.onNode(m).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)}
    private fun focus(m:SemanticsMatcher){see(m);ui.onNode(m).performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()}
    private fun press(k:Key){ui.onRoot().performKeyInput { keyDown(k);keyUp(k) }}
    private fun backFromRoomPhoto(onSpot:Boolean) {
        seed(onSpot)
        // Open the actual tile on the room, including the nested spot's photo.
        Restart(ui).show(app,listOf("room:"+id(1)))
        val roomMenu=hasContentDescription(app.getString(R.string.rooms_more_about,"Trial room"))
        see(roomMenu)
        val tile=hasContentDescription("Shelf photo from ",substring=true) and hasClickAction()
        // Scroll the outer vertical list, not the lazy photo strip inside it.
        ui.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(tile)
        tap(tile)
        see(button(R.string.shelf_photos_mark_plants))
        val target=if(onSpot) "Trial room / Trial shelf" else "Trial room"
        tap(hasText(target) and hasClickAction())
        see(hasContentDescription(app.getString(R.string.rooms_more_about,target)))
    }
    @Test fun photoOnTheRoomReturnsToTheRoomNamedByTheButton()=backFromRoomPhoto(false)
    @Test fun aSpotsPhotoOpenedOnItsParentReturnsToTheSpotNamedByTheButton()=backFromRoomPhoto(true)
    private fun mark() {
        seed()
        // The keyboard journeys require keyboard mode; touch mode intentionally skips most buttons.
        val keys = object : InputModeManager {
            override val inputMode = InputMode.Keyboard
            override fun requestInputMode(inputMode: InputMode) = inputMode == InputMode.Keyboard
        }
        Restart(ui).show {
            CompositionLocalProvider(LocalInputModeManager provides keys) {
                OpenPages(app,CollectionView(),listOf("shelfphoto:"+id(3)),R.string.plants_back) {}
            }
        }
        tap(button(R.string.shelf_photos_mark_plants))
    }
    private val cross get()=hasContentDescription(app.getString(R.string.shelf_photos_mark_keys_label))
    @Test fun onlyTheFocusedCrosshairMovesAndEnterAndSpaceOpenItsPicker() {
        mark();focus(cross);press(Key.DirectionRight);see(hasText("X: 52 %"))
        ui.onRoot().performKeyInput { keyDown(Key.ShiftLeft);keyDown(Key.DirectionDown);keyUp(Key.DirectionDown);keyUp(Key.ShiftLeft) }
        see(hasText("Y: 60 %"));press(Key.Enter);see(hasSetTextAction())
        tap(button(R.string.r7_cancel));focus(cross);press(Key.Spacebar);see(hasSetTextAction())
        assertEquals(1,runBlocking { app.records.open().list(MainSpaces.collection,"photoMarks").size })
    }
    @Test fun escapeClosesThePickerFromItsSearchFieldAndFromAChoiceButton() {
        mark();tap(button(R.string.shelf_photos_pick_title))
        focus(hasSetTextAction());press(Key.Escape)
        ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        tap(button(R.string.shelf_photos_pick_title))
        focus(hasText("Not marked") and hasClickAction());press(Key.Escape)
        ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        see(button(R.string.shelf_mark_done))
        assertEquals(1,runBlocking { app.records.open().list(MainSpaces.collection,"photoMarks").size })
    }
    @Test fun enterAndSpaceOnAnExistingDotToggleItWithoutStartingANewMark() {
        mark();val dot=hasContentDescription("Marked fern") and hasClickAction()
        focus(dot);press(Key.Enter);see(button(R.string.r7_labelremove));ui.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        focus(dot);press(Key.Spacebar);ui.onAllNodes(button(R.string.r7_labelremove)).assertCountEquals(0)
        focus(dot);press(Key.Spacebar);see(button(R.string.r7_labelremove));press(Key.Escape)
        ui.onAllNodes(button(R.string.r7_labelremove)).assertCountEquals(0)
        see(button(R.string.shelf_mark_done))
        assertEquals(1,runBlocking { app.records.open().list(MainSpaces.collection,"photoMarks").size })
    }
}
