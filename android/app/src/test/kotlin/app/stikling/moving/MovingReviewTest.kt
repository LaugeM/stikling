package app.stikling.moving

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.core.moving.*
import app.stikling.core.names.PlantDictionary
import app.stikling.core.storage.*
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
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
class MovingReviewTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private val app get()=ui.activity.application as StiklingApplication
    private val space=MainSpaces.collection
    private val w get()=Words(app.resources)
    private fun id(n:Int)="ac430000-0000-4000-8000-"+n.toString().padStart(12,'0')
    private fun row(kind:String,n:Int,body:JsonObjectBuilder.()->Unit) =
        RawRecord.read(space,kind,buildJsonObject { put("id",id(n));body() }.toString())
    private fun plant(n:Int,at:Int,note:String="")=row("plants",n){
        put("nickname","Trial $n");put("placeId",id(at));put("notes",note);put("futureField",17)
    }
    private fun initial()=listOf(row("places",1){put("name","East")},row("places",2){put("name","North")},
        row("places",3){put("name","West")},plant(11,1),plant(12,1),plant(13,2),plant(14,3))
    private fun see(m:SemanticsMatcher){ui.waitUntil(20_000){ui.onAllNodes(m).fetchSemanticsNodes().isNotEmpty()}}
    private fun tap(label:String){val b=hasText(label) and hasClickAction() and isEnabled();see(b)
        ui.onNode(b).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)}
    @After fun close()=runBlocking{app.records.close()}

    @Test fun previouslyEmptyAndOccupiedRoomsTakeTheirNewLegalDefaultsWithoutLosingAChosenAnswer() {
        val store=runBlocking { app.records.open().also {
            it.saveLocal(initial()+row("places",4){put("name","Porch")})
        } }
        val rev=mutableLongStateOf(0L)
        val restart=Restart(ui)
        restart.show { MovingHouseScreen(CollectionView(space,rev.longValue),{},{},{}) }
        tap(w.get("Moving.Next"))
        fun choice(room:String, move:String)=w.get("Moving.WhatHappensTo",room)+": "+w.get("Moving."+move)
        // One explicit still-legal choice, and one explicit choice that will become impossible.
        tap(choice("East","PlaceLater"));tap(w.get("Moving.CameAlong"))
        tap(choice("North","PlaceLater"));tap(w.get("Moving.GoesTo"))
        ui.onNode(hasSetTextAction()).performScrollTo().performTextInput("Old draft")
        tap(w.get("Moving.Next"))
        see(hasText(w.get("Moving.SummaryHeading")))
        runBlocking { store.saveLocal(listOf(plant(13,4))) }
        ui.runOnIdle { rev.longValue++ }
        restart.now()
        see(hasText(app.getString(R.string.moving_review_changed)))
        see(hasText(choice("North","LeftBehind")))
        see(hasText(choice("Porch","PlaceLater")))
        see(hasText(choice("East","CameAlong")))
        tap(w.get("Moving.Next"))
        see(hasText(w.get("Moving.SummaryHeading")))
        assertTrue(runBlocking { store.list(space,"timeline").isEmpty() })
    }

    @Test fun unrelatedNotesNeverInvalidateTheReviewedWriteAndTheLatestRawFieldsStay()=runBlocking {
        val store=MemoryRecordStore()
        store.saveLocal(initial())
        var count=0
        val s=TransferSession(store,ActiveRecords(),"en",PlantDictionary.Empty,{true},{count++})
        val seen=s.moveRead(legacy=false)
        val east=seen.page.rooms.single{it.id==id(1)}
        val form=MovingDayForm.start(seen.page).copy(day=LocalDate(2025,8,12))
            .choose(east,RoomMove.GoesTo).type(east.id,"New conservatory")
        store.saveLocal(listOf(plant(11,1,"Fresh note")))
        val fresh=s.moveRead(legacy=false)
        assertTrue(fresh.review.changedMoveRooms(seen.review).isEmpty())
        s.commitMove(seen.review.toString(),form)
        assertEquals(1,count)
        val saved=store.find(plant(11,1).key)!!.data
        assertEquals(JsonPrimitive("Fresh note"),saved.webField("notes"))
        assertEquals(JsonPrimitive(17),saved.webField("futureField"))
        assertNotEquals(JsonPrimitive(east.id),saved.webField("placeId"))
        assertEquals(JsonPrimitive("2025-08-12"),store.find(initial().first().key)!!.data.webField("leftOn"))
    }

    @Test fun exchangingTwoSubjectsWithEqualCountsIsDetectedBeforeAnyWrite()=runBlocking {
        val store=MemoryRecordStore();store.saveLocal(initial())
        var count=0
        val s=TransferSession(store,ActiveRecords(),"en",PlantDictionary.Empty,{true},{count++})
        val seen=s.moveRead(legacy=false)
        val form=MovingDayForm.start(seen.page)
        val newer=listOf(plant(11,2),plant(13,1))
        store.saveLocal(newer)
        val fresh=s.moveRead(legacy=false)
        assertEquals(seen.page.rooms,fresh.page.rooms)
        assertEquals(setOf(id(1),id(2)),fresh.review.changedMoveRooms(seen.review).toSet())
        assertTrue(runCatching{s.commitMove(seen.review.toString(),form)}.exceptionOrNull() is IllegalStateException)
        assertEquals(0,count)
        for (item in newer) assertEquals(item.json,store.find(item.key)!!.json)
        assertTrue(store.list(space,"timeline").isEmpty())
    }

    @Test fun nameAndDaySurviveFreshReadThenOnlyChangedRoomsAreReviewedBeforeSave() {
        val store=runBlocking{app.records.open().also { it.saveLocal(initial()) }}
        val rev=mutableLongStateOf(0L)
        val restart=Restart(ui)
        restart.show { MovingHouseScreen(CollectionView(space,rev.longValue),{},{},{}) }
        tap(w.get("Moving.Next"))
        fun typeFor(name:String,text:String,index:Int) {
            tap(w.get("Moving.WhatHappensTo",name)+": "+w.get("Moving.PlaceLater"))
            tap(w.get("Moving.GoesTo"))
            ui.onAllNodes(hasSetTextAction())[index].performScrollTo().performTextInput(text)
        }
        typeFor("East","Morning room",0);typeFor("West","Evening room",1)
        tap(w.get("Moving.Next"))
        val east="East · "+w.get("Moving.SummaryGoesTo","Morning room")
        val west="West · "+w.get("Moving.SummaryGoesTo","Evening room")
        see(hasText(east));see(hasText(west))
        val day=ui.onNode(hasText(w.get("Moving.SummaryDay","<day>").substringBefore("<day>"),substring=true))
            .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text
        // A real process-state restore forces the semantic baseline/date and written names back from disk.
        runBlocking{store.saveLocal(listOf(plant(11,1,"This note arrived elsewhere")))}
        restart.now()
        see(hasText(east));see(hasText(west));see(hasText(day))
        ui.onNodeWithText(app.getString(R.string.moving_review_changed)).assertDoesNotExist()
        runBlocking{store.saveLocal(listOf(plant(11,2,"This note arrived elsewhere")))}
        ui.runOnIdle{rev.longValue++}
        see(hasText(app.getString(R.string.moving_review_changed)))
        ui.onNodeWithText(w.get("Moving.Save")).assertDoesNotExist()
        // Affected rooms are named in the warning list and again in their editable cards; West only in its card.
        for (name in listOf("East","North")) ui.onAllNodesWithText(name).assertCountEquals(2)
        ui.onAllNodesWithText("West").assertCountEquals(1)
        ui.onNode(hasText("Morning room") and hasSetTextAction()).assertExists()
        ui.onNode(hasText("Evening room") and hasSetTextAction()).assertExists()
        tap(w.get("Moving.Next"))
        see(hasText(east));see(hasText(west));see(hasText(day))
    }
}
