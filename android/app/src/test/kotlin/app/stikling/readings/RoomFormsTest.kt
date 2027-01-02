package app.stikling.readings

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.awaitUiSignal
import app.stikling.*
import app.stikling.core.storage.*
import app.stikling.core.sync.PhotoSize
import app.stikling.R
import app.stikling.photos.TestPhotos
import app.stikling.edits.SheetCopy
import app.stikling.plantform.*
import app.stikling.plants.OpenPages
import app.stikling.shelves.ShelfPhotoScreen
import app.stikling.shelves.ShelfPhotosScreen
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.robolectric.Shadows.shadowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the room, grow light and shelf photo forms do with what is typed in them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoomFormsTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private val restart by lazy { Restart(ui) }
    private val app get()=ui.activity.application as StiklingApplication
    private val c=CollectionView(MainSpaces.collection)
    private fun id(n:Int)="a2000000-0000-4000-8000-"+n.toString().padStart(12,'0')
    private fun row(kind:String,n:Int,fields:String)=RawRecord.read(c.space,kind,"{\"id\":\""+id(n)+"\","+fields+"}")
    private fun store(vararg rows:RawRecord)=runBlocking { app.records.open().saveLocal(rows.toList()) }
    private fun stored(kind:String,n:Int)=runBlocking { app.records.open().find(RecordKey(c.space,kind,id(n))) }
    private fun lamp(fields:String)=row("growLights",2,"\"name\":\"Desk lamp\",$fields")

    @Before fun seed() { store(row("places",1,"\"name\":\"Green room\""),row("photos",3,
        "\"subjectType\":\"Place\",\"subjectId\":\""+id(1)+"\"")) }
    @After fun close() { runBlocking { app.records.close() } }

    private fun shown(text:String) { ui.waitUntil("Shows $text",20_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
    private fun box(label:String)=ui.onNode(hasSetTextAction() and hasText(label))
    private fun type(label:String,text:String)=box(label).performScrollTo().performTextReplacement(text)
    private fun tap(text:String)=ui.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    private fun save()=ui.onNode(hasText("Save") and hasClickAction())

    private fun lights(revision:()->Long={0}) {
        restart.show { RoomGrowLightsScreen(CollectionView(c.space,revision()),id(1)){} }
    }
    private fun readings(revision:()->Long={0}) {
        restart.show { RoomReadingsScreen(CollectionView(c.space,revision()),id(1)){} }
    }

    @Test fun correctingALampWaitsForPermissionToUndoAHiddenSyncDeletion() {
        val fields = """"placeId":"${id(1)}","watts":12"""
        store(lamp(fields))
        lights(); shown("Desk lamp · 12 W"); tap("Desk lamp · 12 W"); type("Name", "Fern lamp")
        val removed = lamp(fields + ""","deletedAt":"2026-01-02T10:00:00Z","DeletedAt":null,"future":"kept"""")
        store(removed)
        save().performScrollTo().performClick()
        shown("This was deleted somewhere else")
        assertEquals(removed.json, stored("growLights",2)!!.json)
        tap("Undo the deletion and save")
        shown("Fern lamp · 12 W")
        val restored = stored("growLights",2)!!
        assertTrue(!restored.data.isDeletedToOne() && !restored.isDeleted())
        assertEquals(kotlinx.serialization.json.JsonPrimitive("kept"), restored.data.webField("future"))
    }

    @Test fun addingAGrowLightInTheKeptRoomWritesPlantHistoryAcrossAMixedMerge() {
        val old = row("places",8,""""name":"Old shelf","mergedIntoId":"${id(1)}","deletedAt":"2026-01-01T10:00:00Z","DeletedAt":null""")
        val resident = row("plants",10,""""nickname":"Fern","placeId":"${id(8)}"""")
        val removed = row("plants",11,""""placeId":"${id(8)}","livesElsewhere":null,"deletedAt":"2026-01-01T10:00:00Z","DeletedAt":null""")
        store(old,resident,removed)
        lights(); shown("Add a grow light"); tap("Add a grow light"); shown("Name")
        type("Name","Shelf lamp"); tap("Save")
        ui.waitUntil("The lamp has been committed",20_000) {
            runBlocking { app.records.open().list(c.space,"growLights").isNotEmpty() }
        }
        val logs = runBlocking { app.records.open().list(c.space,"timeline") }
        assertEquals(listOf(id(10)),logs.map { it.data.webField("subjectId")!!.jsonPrimitive.content })
        assertEquals(old.json,stored("places",8)!!.json); assertEquals(removed.json,stored("plants",11)!!.json)
    }

    @Test fun wattsWithAUnitSayWhatIsWrongAndCannotBeSaved() {
        val before=lamp("\"placeId\":\""+id(1)+"\",\"watts\":30")
        store(before);lights()
        shown("Desk lamp · 30 W");tap("Desk lamp · 30 W");shown("Watts")
        type("Watts","40 W")
        shown("Write a number, without letters or units.");save().assertIsNotEnabled()
        type("Watts","40")
        ui.onNodeWithText("Write a number, without letters or units.").assertDoesNotExist();save().assertIsEnabled()
        assertEquals(before.json,stored("growLights",2)!!.json)
    }

    @Test fun aLampMergedAwayFromItsSpotOpensOnTheOneItWasMergedInto() {
        store(row("places",8,"\"name\":\"Old shelf\",\"mergedIntoId\":\""+id(1)+"\",\"deletedAt\":\"2026-01-01T00:00:00Z\""),
            lamp("\"placeId\":\""+id(8)+"\""))
        lights()
        shown("Desk lamp");tap("Desk lamp");shown("What it lights")
        ui.onNode(hasText("Green room") and isSelectable()).assertIsSelected()
        ui.onNodeWithText("—").assertDoesNotExist()
        save().assertIsEnabled()
    }

    @Test fun aLampWithoutARoomOrSpotAsksForOneBeforeItCanBeSaved() {
        store(row("places",9,"\"name\":\"Bay window\""),lamp("\"placeId\":\""+id(1)+"\""))
        var revision by mutableLongStateOf(0)
        lights { revision }
        shown("Desk lamp");tap("Desk lamp");shown("What it lights")
        store(row("places",1,"\"deletedAt\":\"2026-01-02T00:00:00Z\""));revision++
        shown("Pick the room or spot it lights.");save().assertIsNotEnabled()
        ui.onNodeWithText("—").assertDoesNotExist()
        tap("Bay window");save().assertIsEnabled()
    }

    @Test fun aReadingsDayIsPickedFromACalendar() {
        readings()
        shown("Add a reading");tap("Add a reading");shown("Note")
        ui.onNode(hasSetTextAction() and hasText("Date")).assertDoesNotExist()
        tap("Date");shown("Choose date")
    }

    @Test fun aRestoredReadingKeepsTheNoteAndPositionThroughBothLoadingScreens() {
        val real = runBlocking { app.records.open() }
        val cold = AtomicBoolean(false)
        val sessionStarted = CompletableDeferred<Unit>()
        val allowSession = CompletableDeferred<Unit>()
        val snapshotStarted = CompletableDeferred<Unit>()
        val allowSnapshot = CompletableDeferred<Unit>()
        val store = object : RecordStore by real {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                if (cold.get() && kind == "places") {
                    snapshotStarted.complete(Unit)
                    allowSnapshot.await()
                }
                return real.list(space, kind)
            }
        }
        lateinit var focus: FocusManager
        restart.show {
            focus = LocalFocusManager.current
            Box(Modifier.height(320.dp)) {
                RoomReadingsScreen(c, id(1), openStore = {
                    if (cold.get()) {
                        sessionStarted.complete(Unit)
                        allowSession.await()
                    }
                    store
                }, onBack = {})
            }
        }
        shown("Add a reading"); tap("Add a reading"); shown("Note")
        val note = "Cooler near the window"
        type("Note", note)
        ui.runOnIdle { focus.clearFocus() }
        box("Note").performScrollTo()
        ui.settle()
        val vertical = SemanticsProperties.VerticalScrollAxisRange
        fun range(child: SemanticsMatcher) = ui.onNode(SemanticsMatcher.keyIsDefined(vertical) and hasAnyDescendant(child))
            .fetchSemanticsNode().config[vertical]
        val before = range(hasText("Cancel")).value()
        assertTrue("The reader left the form below the fold", before > 0f)
        fun checkWait(gate: CompletableDeferred<Unit>) {
            ui.awaitUiSignal("The requested local read is waiting", 20_000) { gate.isCompleted }
            ui.settle()
            ui.onNodeWithText(note).assertDoesNotExist()
            val spinner = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
            assertEquals(0f, range(spinner).maxValue(), 0f)
        }
        restart.stop()
        cold.set(true)
        try {
            restart.start()
            checkWait(sessionStarted)
            allowSession.complete(Unit)
            checkWait(snapshotStarted)
            allowSnapshot.complete(Unit)
            shown(note); ui.settle()
            box("Note").assertTextContains(note)
            // Do not scroll after restoration: this must be the old position, not a new scroll to the note.
            assertEquals(before, range(hasText("Cancel")).value(), 1f)
            assertTrue(runBlocking { real.list(c.space, "placeReadings").isEmpty() })
        } finally {
            allowSession.complete(Unit)
            allowSnapshot.complete(Unit)
        }
    }

    @Test fun whatIsTypedStaysWhenTheRoomIsRemovedSomewhereElse() {
        var revision by mutableLongStateOf(0)
        readings { revision }
        shown("Add a reading");tap("Add a reading");shown("Note")
        type("Note","Cold by the door")
        store(row("places",1,"\"deletedAt\":\"2026-01-02T00:00:00Z\""));revision++
        shown("This room or spot is gone.")
        box("Note").assertTextContains("Cold by the door");save().assertIsNotEnabled()
        // Back still asks before it drops the text
        tap("Cancel");shown("Leave without saving?")
    }

    @Test fun aLongDraftIsKeptWithThePersonsOpenSheetsAndRemovedWithTheForm() {
        fun drafts()=SheetCopy.folder(app.noBackupFilesDir,ActiveRecords().person).listFiles().orEmpty()
            .filter { it.name.endsWith(".draft") }
        readings()
        shown("Add a reading");tap("Add a reading");shown("Note")
        val long="a".repeat(20_000)
        type("Note",long)
        restart.now()
        shown("Note");box("Note").assertTextContains(long)
        assertEquals(1,drafts().size)
        assertTrue(!File(app.noBackupFilesDir,"room-sheets").exists())
        tap("Cancel");shown("Leave without saving?");ui.onNode(hasText("Leave") and hasClickAction()).performClick()
        ui.waitUntil("The draft file is gone",20_000) { drafts().isEmpty() }
    }

    /** Shows [screen] as a tab does, and returns what another tab does when it is tapped. */
    private fun withGuard(screen:@androidx.compose.runtime.Composable ()->Unit):(()->Unit)->Unit {
        lateinit var forms:UnsavedForms
        restart.show {
            forms=rememberUnsavedForms()
            CompositionLocalProvider(LocalUnsavedForms provides forms,LocalFormPlace provides FormPlace.More) {
                screen()
                UnsavedFormsDialog(forms)
            }
        }
        return { go -> ui.runOnIdle { forms.ask({ _,_->true },go) } }
    }

    @Test fun anotherTabAsksBeforeItDropsATypedReading() {
        var left=false
        val tab=withGuard { RoomReadingsScreen(c,id(1)){} }
        shown("Add a reading");tap("Add a reading");shown("Note")
        type("Note","Typed")
        tab { left=true }
        shown("Leave without saving?");assertTrue(!left)
        ui.onNode(hasText("Leave") and hasClickAction()).performClick()
        shown("Add a reading");assertTrue(left)
    }

    @Test fun thePickedShelfRoomFollowsItsIdAcrossSyncAndRotationButTypedTextStaysTyped() {
        var revision by mutableLongStateOf(0)
        restart.show { ShelfPhotosScreen(CollectionView(c.space,revision),{},{_,_->},placeFilter=id(1)) }
        shown("Add a photo"); tap("Add a photo"); shown("What is in the photo?")
        val label = "What is in the photo?"
        box(label).assertTextContains("Green room")
        restart.turn()
        store(row("places",1,""""name":"North shelf""""), row("places",6,""""name":"Green room"""")); revision++
        ui.waitUntil(20_000) {
            ui.onAllNodes(hasSetTextAction() and hasText("North shelf")).fetchSemanticsNodes().size == 1
        }
        store(row("places",1,""""deletedAt":"2026-01-02T10:00:00Z"""")); revision++
        shown("This room or spot is gone.")
        type(label,"A newly typed room")
        ui.onNodeWithText("This room or spot is gone.").assertDoesNotExist()
        restart.now(); shown(label); box(label).assertTextContains("A newly typed room")
    }

    private fun chooseShelfFile(): String {
        val uri = Uri.parse("content://gallery.test/shelf")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(TestPhotos.jpeg()) }
        tap("Add a photo"); ui.onNodeWithText("Choose from gallery").performClick()
        ui.activityRule.scenario.onActivity {
            val picker = shadowOf(it).nextStartedActivityForResult
            shadowOf(it).receiveResult(picker.intent,Activity.RESULT_OK,Intent().setData(uri))
        }
        ui.waitUntil("The shelf photo is waiting",20_000) {
            app.photos.state.value.let { it.busy.isEmpty() && !it.waiting.isNullOrEmpty() }
        }
        return app.photos.state.value.waiting!!.single().id
    }

    @Test fun selectingTheOnlyRoomAfterOppositeMergesOpensTheSavedShelfPhoto() {
        val first = row("places",1,""""name":"Green room","createdAt":"2025-11-01T10:00:00Z","deletedAt":"2026-01-01T10:00:00Z","mergedIntoId":"${id(6)}"""")
        val later = row("places",6,""""name":"Blue room","createdAt":"2025-11-02T10:00:00Z","deletedAt":"2026-01-01T10:00:00Z","mergedIntoId":"${id(1)}"""")
        store(later,first)
        var opened: String? = null
        restart.show { ShelfPhotosScreen(c,{},{photo,_->opened=photo}) }
        shown("Add a photo"); tap("Add a photo"); shown("What is in the photo?")
        tap("Green room")
        val waiting = chooseShelfFile()
        tap("Save")
        ui.waitUntil("The saved shelf photo opens",20_000) { ui.settle(); opened == waiting }
        val photo = runBlocking { app.records.open().find(RecordKey(c.space,"photos",waiting)) }
        assertEquals(id(1),photo!!.data.webField("subjectId")!!.jsonPrimitive.content)
        assertEquals(first.json,stored("places",1)!!.json); assertEquals(later.json,stored("places",6)!!.json)
    }

    @Test fun aPhotoStillWaitsWhenTheRoomChosenForItWasDeletedForSync() {
        var opened: String? = null
        store(row("places",6,""""name":"Blue room""""))
        restart.show { ShelfPhotosScreen(c,{},{photo,_->opened=photo},placeFilter=id(1)) }
        shown("Add a photo"); tap("Add a photo"); shown("What is in the photo?")
        val waiting = chooseShelfFile()
        val gone = row("places",1,""""name":"Green room","deletedAt":"2026-01-01T10:00:00Z","DeletedAt":null""")
        store(gone) // No screen refresh: the old Save button still looks enabled.
        save().performScrollTo().performClick()
        shown(app.getString(R.string.plant_form_not_saved))
        assertEquals(listOf(waiting),app.photos.state.value.waiting!!.map { it.id })
        assertEquals(null,runBlocking { app.records.open().find(RecordKey(c.space,"photos",waiting)) })
        restart.turn(); shown("This room or spot is gone."); tap("Blue room"); tap("Save")
        ui.waitUntil("The same photo opens for marking",20_000) { ui.settle(); opened == waiting }
        val storedPhoto = runBlocking { app.records.open().find(RecordKey(c.space,"photos",waiting)) }
        assertEquals(id(6),storedPhoto!!.data.webField("subjectId")!!.jsonPrimitive.content)
        assertEquals(gone.json,stored("places",1)!!.json)
    }

    @Test fun anotherTabAsksBeforeItDropsAShelfPhotoBeingAdded() {
        var left=false
        val tab=withGuard { ShelfPhotosScreen(c,{},{_,_->}) }
        shown("Add a photo");tap("Add a photo");shown("What is in the photo?")
        type("What is in the photo?","Windowsill")
        tab { left=true }
        shown("Leave without saving?");assertTrue(!left)
        ui.onNode(hasText("Leave") and hasClickAction()).performClick()
        shown("Add a photo");assertTrue(left)
    }

    @Config(qualifiers="da-rDK-w412dp-h907dp")
    @Test fun aStoredHalfHourHasADecimalCommaInDanishAndIsKeptWhenAnotherFieldChanges() {
        store(lamp("\"placeId\":\""+id(1)+"\",\"hoursPerDay\":7.5"))
        lights()
        ui.waitUntil("Shows the lamp",20_000) { ui.onAllNodesWithText("Desk lamp",substring=true).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText("Desk lamp",substring=true) and hasClickAction()).performScrollTo().performClick()
        shown("7,5")
        box("Navn").performScrollTo().performTextReplacement("Hyldelampe")
        ui.onNode(hasText("Gem") and hasClickAction()).performScrollTo().performClick()
        ui.waitUntil("The lamp is saved",20_000) { stored("growLights",2)!!.json.contains("Hyldelampe") }
        assertTrue(stored("growLights",2)!!.json.contains("\"hoursPerDay\":7.5"))
    }

    @Test fun theMessageOfAFailedSaveGoesWithItsForm() {
        val actions=ScreenActions(CoroutineScope(Dispatchers.IO)) { true }
        actions.run { error("The database is full") }
        ui.waitUntil(20_000) { actions.error && !actions.busy }
        actions.forgetError()
        assertTrue(!actions.error)
    }

    @Test fun theNewerVersionQuestionNamesPlacesAndStaysWhenThePhoneIsTurned() {
        store(row("places",8,"\"name\":\"Bay window\""),row("places",9,"\"name\":\"Hall\""),
            lamp("\"placeId\":\""+id(1)+"\""))
        lights()
        shown("Desk lamp");tap("Desk lamp");shown("What it lights")
        tap("Hall")
        store(lamp("\"placeId\":\""+id(8)+"\""))
        save().performScrollTo().performClick()
        shown("There is a newer version")
        ui.onAllNodes(hasText("a2000000",substring=true)).assertCountEquals(0)
        restart.turn()
        shown("There is a newer version")
    }

    @Test fun turningThePhoneDoesNotStopASaveUnderWay() {
        store(lamp("\"placeId\":\""+id(1)+"\""))
        lights()
        shown("Desk lamp");tap("Desk lamp");shown("What it lights")
        type("Name","Shelf lamp")
        val held=CompletableDeferred<Unit>()
        val release=CompletableDeferred<Unit>()
        // Asked for here, since the activity can't be had from another thread while this one waits
        val records=app.records
        CoroutineScope(Dispatchers.IO).launch {
            records.open().withPullLock { held.complete(Unit);release.await() }
        }
        try {
            ui.waitUntil(20_000) { held.isCompleted }
            save().performScrollTo().performClick()
            restart.turn()
        } finally { release.complete(Unit) }
        ui.waitUntil("The lamp is saved",20_000) { stored("growLights",2)!!.json.contains("Shelf lamp") }
        // And the form that came back closes, as it would have
        shown("Add a grow light")
    }

    @Test fun aShelfPhotoWithOnlyItsLocalOriginalIsVisibleFromTheListThroughToTheDetail() {
        runBlocking {
            app.media.putFetchedPhoto(c.space,id(3),PhotoSize.Full,
                TestPhotos.jpeg())
        }
        restart.show(app,listOf("shelf:"+id(1)))
        shown("None marked")
        ui.waitUntil(20_000) {
            ui.onAllNodes(hasContentDescription("Shelf photo from", substring=true), useUnmergedTree=true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        tap("None marked"); shown("Mark plants")
        ui.waitUntil(20_000) {
            ui.onAllNodesWithContentDescription("Shelf photo of Green room", useUnmergedTree=true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun backClosesTheListOfPlantsBeforeItLeavesThePhoto() {
        var left=0
        restart.show { ShelfPhotoScreen(c,id(3),{left++},{}) }
        shown("Mark plants");tap("Mark plants");tap("Which plant is it?");shown("Search your plants")
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitUntil(20_000) { ui.onAllNodesWithText("Search your plants").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Which plant is it?").assertExists()
        assertEquals(0,left)
    }

    /** The room's list of photos is where back goes from a photo opened from it, so the button says that. */
    @Test fun aPhotoOpenedFromARoomsListSaysItGoesBackToTheList() {
        restart.show(app,listOf("shelf:"+id(1)))
        shown("None marked");tap("None marked")
        shown("Mark plants")
        tap("Shelf photos")
        shown("Add a photo")
    }

    @Test fun changingAReadingNotePreservesTheNewerRawTemperatureAndWindow() {
        fun reading(temp: String, window: String) = row("placeReadings", 4,
            """"placeId":"${id(1)}","day":"2025-01-01","temperatureC":$temp,"window":"$window"""")
        store(reading("20", "West"))
        readings(); shown("Correct a reading"); tap("Correct a reading"); shown("Note")
        type("Note", "At noon")
        val newer = reading("18.375", "  East  ")
        store(newer)
        save().performScrollTo().performClick()
        shown("Add a reading")
        val result = stored("placeReadings",4)!!.data
        assertEquals(newer.data.webField("temperatureC"), result.webField("temperatureC"))
        assertEquals(newer.data.webField("window"), result.webField("window"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive("At noon"), result.webField("notes"))
    }
}
