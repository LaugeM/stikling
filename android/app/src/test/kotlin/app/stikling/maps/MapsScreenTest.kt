package app.stikling.maps

import android.content.res.Configuration
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import app.stikling.plantform.*
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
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

/** Map actions work both through the visible drawing and through the individually focusable spoken controls. */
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
    /** One plant has a selected subject card, not the group-only “All on …” action. */
    private fun selectedFernAt(spot: String) {
        val placeLabel = hasText(spot) and !hasClickAction()
        val openPlant = button(text(R.string.map_open_plant))
        app.waitUntil(10_000) {
            app.onAllNodes(placeLabel).fetchSemanticsNodes().size == 1 &&
                app.onAllNodes(openPlant).fetchSemanticsNodes().size == 1 &&
                app.onAllNodes(hasText("Fern") and heading).fetchSemanticsNodes().size == 1
        }
        app.onNode(placeLabel).assertExists()
        app.onNode(openPlant).assertIsEnabled()
        app.onNode(button(text(R.string.map_all_on_spot,spot))).assertDoesNotExist()
    }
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

    /** Helpers may now use the camera on a round, but never edit the map or create put-offs. */
    @Test fun helperCanOpenThePlantAndRoundWithoutMapEditing() {
        val s = session(ActiveRecords(Login("synthetic"), mid(10), mid(11), CollectionRole.Helper))
        val book = sample(s)
        val room = book.place(mid(1))!!
        var destination: MapLink? = null
        app.activityRule.scenario.onActivity { activity -> activity.setContent {
            StiklingTheme { RoomView(s, book, room, room.id, mid(9), null, {}, { destination = it }, {}) }
        } }
        headingOnScreen("Map of Hall")
        app.onNodeWithText(text(R.string.map_arrange)).assertDoesNotExist()
        tap(text(R.string.rooms_go_round))
        assertEquals(MapLink.Round(room.id, null), destination)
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

    private fun spot(n: Int, name: String, x: Int, outside: Boolean = false) =
        RawRecord.read(MainSpaces.collection, "places",
            """{"id":"${mid(n)}","roomId":"${mid(1)}","name":"$name","outdoors":$outside,"map":{"kind":"Floor","wall":"Back","x":$x,"width":1,"depth":1}}""")

    private fun sampleRoom(s: MapsSession) = runBlocking {
        store.saveLocal(listOf(mapRoom(1, "Hall"), spot(3, "Balcony", 0, true), spot(4, "Bench", 1),
            RawRecord.read(s.active.space, "plants",
                """{"id":"${mid(9)}","nickname":"Fern","placeId":"${mid(3)}"}""")))
        s.book()
    }

    private fun showRoom(s: MapsSession, initial: MapBook, subject: String? = null) {
        app.activityRule.scenario.onActivity { activity -> activity.setContent {
            StiklingTheme {
                var book by remember(initial) { mutableStateOf(initial) }
                RoomView(s, book, book.room(mid(1))!!, mid(1), subject, null, {}, {}, {
                    book = runBlocking { s.book() }
                })
            }
        } }
        app.settle()
        headingOnScreen(text(R.string.map_title, "Hall"))
    }

    @Test fun drawingTakesAMoveAndFollowsItWithoutLosingUndoAtTheQuarantinePrompt() {
        val s = session()
        showRoom(s, sampleRoom(s))
        tap("Flat")
        app.onNode(button("Flat")).assertIsSelected()
        tap("Balcony")
        tap("Fern")
        app.onNode(button(text(R.string.map_whole_room))).assertExists() // actually zoomed before Move
        tap("Move")
        val drawing = app.onNodeWithContentDescription("Map of Hall").performScrollTo()
        drawing.performTouchInput {
            // Centre of Bench (3.5, 0.5) on the 4 by 3 metre flat plan.
            val k = minOf(width * .93f / 4f, height * .9f / 3f)
            click(androidx.compose.ui.geometry.Offset(width / 2f + 1.5f * k, height / 2f - k))
        }
        waitFor("Fern came in from outside.")
        assertEquals(mid(4), runBlocking { s.book() }.items.single().at)
        selectedFernAt("Bench")
        tap("Not now")
        app.onNodeWithText("Fern came in from outside.").assertDoesNotExist()
        tap("Undo")
        waitFor("Fern is back where it was.")
        selectedFernAt("Balcony")
        assertEquals(mid(3), runBlocking { s.book() }.items.single().at)
    }

    @Test fun quarantineSaysNothingWasSavedWhenThePlantWentBackOutside() {
        val s = session()
        showRoom(s, sampleRoom(s))
        tap("Flat")
        tap("Balcony")
        tap("Fern")
        tap("Move")
        val drawing = app.onNodeWithContentDescription("Map of Hall").performScrollTo()
        drawing.performTouchInput {
            val k = minOf(width * .93f / 4f, height * .9f / 3f)
            click(androidx.compose.ui.geometry.Offset(width / 2f + 1.5f * k, height / 2f - k))
        }
        waitFor(text(R.string.map_came_in, "Fern"))
        // Another device put the plant back outside before the person answered the question
        val key = RecordKey(s.active.space, "plants", mid(9))
        val outside = runBlocking {
            val row = store.find(key)!!
            store.saveLocal(listOf(RawRecord.read(row.key.space, row.key.kind,
                JsonObject(row.data + ("placeId" to JsonPrimitive(mid(3)))).toString())))
            store.find(key)!!.json
        }
        tap(text(R.string.map_quarantine))
        waitFor(text(R.string.map_inspect_nothing_saved))
        app.onNodeWithText(text(R.string.map_inspect_nothing_saved)).performScrollTo().assertIsDisplayed()
        // Nothing was written, and the question is gone
        assertEquals(outside, runBlocking { store.find(key)!!.json })
        assertTrue(runBlocking { store.list(s.active.space, "pestTreatments") }.isEmpty())
        app.onNode(button(text(R.string.map_quarantine))).assertDoesNotExist()
        assertEquals(mid(3), runBlocking { s.book() }.items.single().at)
    }

    @Test fun legendOnlyShowsTheSwatchesInUseAndExplainsThemInWords() {
        val s = session()
        val book = sampleRoom(s)
        runBlocking {
            store.saveLocal(listOf(
                RawRecord.read(s.active.space,"careLogs","""{"id":"${mid(40)}","plantId":"${mid(9)}","kind":"Watered","occurredOn":"2026-12-29"}"""),
                RawRecord.read(s.active.space,"placeReadings","""{"id":"${mid(41)}","placeId":"${mid(4)}","day":"2026-12-28","lux":1200}"""),
                RawRecord.read(s.active.space,"pestCases","""{"id":"${mid(42)}","scope":"PickedPlants","plantIds":["${mid(9)}"],"pest":"Thrips","startedOn":"2026-12-27"}""")))
        }
        showRoom(s, book)
        tap("Last watered")
        waitFor("Within a week")
        app.onNodeWithTag("map-key-Water-0").assertExists()
        app.onNodeWithText("Over 2 weeks ago").assertDoesNotExist()
        tap("Light")
        app.onNodeWithTag("map-key-Light-0").performScrollTo().assertIsDisplayed()
        app.onNodeWithTag("map-key-Light-4").assertExists()
        app.onNodeWithTag("map-key-Light-3").assertDoesNotExist()
        tap("Pests")
        app.onNodeWithTag("map-key-Pests-1").performScrollTo().assertIsDisplayed()
        app.onAllNodesWithText("Pests seen").onFirst().assertExists()
    }

    @Test fun bothMapsUseWebCountsAndOnlyAnUnarrangedSpotGetsTheHint() {
        val s = session()
        val book = sampleRoom(s)
        showRoom(s, book)
        app.onNodeWithText("1 plant").assertExists()
        app.onNodeWithText("empty").assertExists()
        app.onNodeWithText("How to look at the room").assertDoesNotExist()
        app.onNodeWithText("Some spots aren't arranged yet.").assertDoesNotExist()
        val guessed = RawRecord.read(s.active.space,"places","""{"id":"${mid(5)}","name":"Shelf","roomId":"${mid(1)}"}""")
        val mixed = runBlocking { store.saveLocal(listOf(guessed,mapRoom(2,"Studio"))); s.book() }
        showRoom(s, mixed)
        app.onNodeWithText("Some spots aren't arranged yet.").assertExists()
        app.activityRule.scenario.onActivity { it.setContent { StiklingTheme { HomeView(s.active,mixed,back={},open={}) } } }
        app.settle()
        headingOnScreen("Map of the home")
        app.onNodeWithText("1 plant").assertExists()
        app.onNodeWithText("empty").assertExists()
    }

    @Test fun oldRoomSaysWhenItWasLeftAndCannotBeArranged() {
        val s = session()
        val old = RawRecord.read(s.active.space,"places","""{"id":"${mid(1)}","name":"Hall","leftOn":"2026-12-01"}""")
        val book = runBlocking { store.saveLocal(listOf(old)); s.book() }
        showRoom(s,book)
        waitFor("From before the move, left 1 Dec 2026")
        app.onNode(button("Arrange")).assertDoesNotExist()
        app.onNodeWithText("This layout is a guess.").assertDoesNotExist()
    }

    @Test @Config(qualifiers="da-rDK-w360dp-h640dp-port")
    fun aRoomEditNamesItsChangesAndShowsItsSelectionAndPositionInDanishFeet() {
        val s = MapsSession(store, ActiveRecords(), "da", {true}, {}, true, TimeZone.UTC, mapClock)
        val book = sampleRoom(s)
        val room = book.rooms.single()
        app.activityRule.scenario.onActivity { activity -> activity.setContent {
            StiklingTheme { RoomArrangeView(s,book,room,mid(4),{}, {}) }
        } }
        app.settle()
        headingOnScreen(text(R.string.map_edit_title, "Hall"))
        app.onNode(button("Bench")).assertIsSelected()
        app.onNode(button(text(R.string.map_kind_floor))).assertIsSelected()
        app.onNode(button(text(R.string.map_wall_back))).assertIsSelected()
        val unit = text(R.string.map_unit_ft)
        app.onNodeWithText(text(R.string.map_position, "9,84 $unit", "0 $unit")).performScrollTo().assertIsDisplayed()
        tap(text(R.string.map_size_small))
        app.onNode(button(text(R.string.map_size_small))).assertIsSelected()
        tap(text(R.string.rooms_cancel))
        app.onNodeWithText(text(R.string.map_room_unsaved)).assertExists()
        app.onNodeWithText(text(R.string.map_home_unsaved)).assertDoesNotExist()
        assertEquals("Tjekket, ingen tegn",text(R.string.map_seen_no_signs))
    }

    private fun keepHomeWhenGoingOn(save: Boolean) {
        val saves = AtomicInteger()
        val s = session(saved = { saves.incrementAndGet() })
        val original = sample(s)
        val guard = UnsavedForms({})
        val backs = AtomicInteger()
        app.activityRule.scenario.onActivity { activity -> activity.setContent {
            StiklingTheme {
                val holder = rememberSaveableStateHolder()
                var child by remember { mutableStateOf(false) }
                var book by remember { mutableStateOf(original) }
                CompositionLocalProvider(LocalUnsavedForms provides guard, LocalFormPlace provides FormPlace.More) {
                    holder.KeepPage(if (child) "room" else "home") {
                        if (child) RoomArrangeView(s,book,book.room(mid(1))!!,null,{
                            book = runBlocking { s.book() }; child = false
                        }, {})
                        else HomeArrangeView(s,book,{backs.incrementAndGet()},{ child = true })
                    }
                }
            }
        } }
        app.settle()
        headingOnScreen(text(R.string.map_home_edit_title))
        app.onNode(button("Hall")).assertIsSelected()
        tap(text(R.string.map_turn))
        tap(text(R.string.map_home_change_size, "Hall"))
        tap(text(if(save) R.string.map_home_save_and_go else R.string.map_home_go_without_saving))
        headingOnScreen(text(R.string.map_edit_title,"Hall"))
        app.runOnIdle { assertEquals("[]", guard.save()) }
        tap(text(R.string.rooms_cancel))
        headingOnScreen(text(R.string.map_home_edit_title))
        orientationShouldRead(if(save) 90 else 0)
        tap(text(R.string.map_turn))
        orientationShouldRead(if(save) 180 else 90)
        assertEquals(0,backs.get())
        assertEquals(if(save) 1 else 0,saves.get())
        assertEquals(if(save) 1 else 0,runBlocking { s.book() }.home().first { it.at.id==mid(1) }.at.turn)
    }

    @Test fun fromTheRoomsPageSaveAndGoThroughBothEditorsAndBackToTheSavedHome() {
        val installed = app.activity.application as StiklingApplication
        runBlocking {
            installed.records.open().saveLocal(listOf(mapRoom(1,"Hall"),mapRoom(2,"Studio")))
        }
        app.activityRule.scenario.onActivity { activity -> activity.setContent {
            StiklingTheme { RoomsWithPages(CollectionView()) {} }
        } }
        app.settle()
        waitFor(text(R.string.map_home_title))
        tap(text(R.string.map_home_title))
        headingOnScreen(text(R.string.map_home_title))
        tap(text(R.string.map_home_edit_title))
        headingOnScreen(text(R.string.map_home_edit_title))
        tap("Hall")
        tap(text(R.string.map_turn))
        tap(text(R.string.map_home_change_size,"Hall"))
        tap(text(R.string.map_home_save_and_go))
        headingOnScreen(text(R.string.map_edit_title,"Hall"))
        tap(text(R.string.rooms_cancel))
        headingOnScreen(text(R.string.map_home_edit_title))
        orientationShouldRead(90)
        tap(text(R.string.map_turn))
        orientationShouldRead(180)
    }

    @Test fun savedHomeDoesNotAskOnTabChangeAndCanBeEditedAgainOnBack() = keepHomeWhenGoingOn(true)
    @Test fun droppedHomeDraftIsNotRestoredOnBack() = keepHomeWhenGoingOn(false)

    @Test fun tappingAnEmptyHangerInWallViewMovesThePlantThere() {
        val s = session()
        val hook = RawRecord.read(s.active.space, "places",
            """{"id":"${mid(6)}","roomId":"${mid(1)}","name":"Empty hook","map":{"kind":"Hanging","wall":"Back","width":1,"x":1,"raised":1.5}}""")
        val book = runBlocking {
            store.saveLocal(listOf(mapRoom(1,"Hall"),spot(3,"Desk",0),hook,RawRecord.read(s.active.space,"plants",
                """{"id":"${mid(9)}","nickname":"Fern","placeId":"${mid(3)}"}"""))); s.book()
        }
        val ceiling = book.scene(book.rooms.single()).h.toFloat()
        showRoom(s,book)
        tap(text(R.string.map_view_wall))
        tap("Desk")
        tap("Fern")
        tap(text(R.string.map_move))
        app.onNodeWithContentDescription("Map of Hall").performScrollTo().performTouchInput {
            val k = minOf(width * .93f / 4f, height * .9f / ceiling)
            click(androidx.compose.ui.geometry.Offset(width / 2f + 1.5f * k, height / 2f + (ceiling / 2 - 1.5f) * k))
        }
        selectedFernAt("Empty hook")
        assertEquals(mid(6),runBlocking { s.book() }.items.single().at)
    }

    /** Enter the real map route, keep it and its colour mounted, then deliver a real store change. */
    private fun mountedMap(input: List<RawRecord>): androidx.compose.runtime.MutableLongState {
        val installed = app.activity.application as StiklingApplication
        runBlocking { installed.records.open().saveLocal(input) }
        val revision = androidx.compose.runtime.mutableLongStateOf(0L)
        val route = MapPageRoute.read(MapPageRoute.forPlace(mid(1)))
        app.activityRule.scenario.onActivity { activity -> activity.setContent {
            StiklingTheme { NativeMapPage(route,ActiveRecords(),revision.longValue,{}, {}, {}) }
        } }
        app.settle()
        headingOnScreen(text(R.string.map_title,"Hall"))
        return revision
    }

    @Test fun aSyncedReadingUpdatesTheOpenKeyAndSpotWithoutReselectingLight() {
        val revision = mountedMap(listOf(mapRoom(1,"Hall"), spot(4,"Bench",1)))
        tap(text(R.string.map_colour_light))
        waitFor(text(R.string.map_light_none))
        tap("Bench") // keep both the selected spot and the colour through the revision
        val installed = app.activity.application as StiklingApplication
        val light = RawRecord.read(MainSpaces.collection,"placeReadings",
            """{"id":"${mid(99)}","placeId":"${mid(4)}","day":"2026-12-28","lux":1200,"updatedAt":"2026-12-28T12:15:00Z"}""")
        runBlocking {
            val records = installed.records.open()
            records.saveFromServer(listOf(ServerCopy(light,null)))
            assertNotNull(records.find(light.key))
        }
        app.runOnIdle { revision.longValue++ }
        waitFor(text(R.string.map_light_reading,"1,200 lux","28 Dec 2026"))
        app.onNodeWithText(text(R.string.map_light_none)).assertDoesNotExist()
        app.onNodeWithTag("map-key-Light-0").assertExists()
        app.onNode(button(text(R.string.map_colour_light))).assertIsSelected()
        app.onNode(button(text(R.string.map_whole_room))).assertExists()
    }

    @Test fun checkingANeighbourOnTheOpenPestMapRefreshesItsMarksAndRemovesTheAction() {
        fun plant(n:Int,name:String) = RawRecord.read(MainSpaces.collection,"plants",
            """{"id":"${mid(n)}","nickname":"$name","placeId":"${mid(4)}"}""")
        val pest = RawRecord.read(MainSpaces.collection,"pestCases",
            """{"id":"${mid(42)}","scope":"PickedPlants","plantIds":["${mid(8)}"],"foundOnPlantIds":["${mid(8)}"],"pest":"Thrips","startedOn":"2020-03-14"}""")
        mountedMap(listOf(mapRoom(1,"Hall"),spot(4,"Bench",1),plant(8,"Fern"),plant(9,"Palm"),pest))
        tap(text(R.string.map_colour_pests))
        waitFor(text(R.string.map_pests_to_check))
        tap("Bench")
        tap(text(R.string.map_seen_no_signs))
        waitFor(text(R.string.map_pests_checked))
        // The map reads its marks again when the saved records arrive, and the key is away while it does.
        app.waitUntil(10000) {
            app.onAllNodesWithTag("map-key-Pests-${MapPest.Checked.ordinal}").fetchSemanticsNodes().isNotEmpty()
        }
        app.onNodeWithTag("map-key-Pests-${MapPest.ToCheck.ordinal}").assertDoesNotExist()
        app.onNode(button(text(R.string.map_seen_no_signs))).assertDoesNotExist()
        app.onNode(button(text(R.string.map_colour_pests))).assertIsSelected()
        val installed = app.activity.application as StiklingApplication
        assertEquals(1,runBlocking { installed.records.open().list(MainSpaces.collection,"pestTreatments") }.size)
    }

    @Test fun anImportedThickShelfDoesNotShowThreeHeightChipsAsSelected() {
        val s = session()
        val room = RawRecord.read(s.active.space,"places",
            """{"id":"${mid(1)}","name":"Hall","map":{"width":4,"depth":3,"height":2.4}}""")
        val shelf = RawRecord.read(s.active.space,"places",
            """{"id":"${mid(4)}","roomId":"${mid(1)}","name":"Shelf","map":{"kind":"WallShelf","wall":"Back","height":1.5,"raised":0.7,"x":0.499}}""")
        val book = runBlocking { store.saveLocal(listOf(room,shelf)); s.book() }
        app.activityRule.scenario.onActivity { it.setContent { StiklingTheme {
            RoomArrangeView(s,book,book.rooms.single(),mid(4),{}, {})
        } } }
        app.settle()
        headingOnScreen(text(R.string.map_edit_title,"Hall"))
        app.onNode(button(text(R.string.map_along_centre))).assertIsSelected()
        for (label in listOf(R.string.map_height_low,R.string.map_height_middle,R.string.map_height_high))
            app.onNode(button(text(label))).assertIsNotSelected()
    }

    @Test fun aWallTapNearTheNamedMatMovesThePlantButBareWallDoesNot() {
        val s = session()
        fun place(n:Int,name:String,kind:String,x:Double) = RawRecord.read(s.active.space,"places",
            """{"id":"${mid(n)}","roomId":"${mid(1)}","name":"$name","map":{"kind":"$kind","wall":"Back","x":$x,"width":1,"depth":0.5}}""")
        val book = runBlocking {
            store.saveLocal(listOf(mapRoom(1,"Hall"),place(3,"Desk","Table",0.0),place(4,"Gulvmåtten","Floor",0.5),
                RawRecord.read(s.active.space,"plants","""{"id":"${mid(9)}","nickname":"Fern","placeId":"${mid(3)}"}""")))
            s.book()
        }
        showRoom(s,book)
        tap(text(R.string.map_view_wall))
        tap("Desk")
        tap("Fern")
        tap(text(R.string.map_move))
        val drawing = app.onNodeWithContentDescription("Map of Hall").performScrollTo()
        val density = app.activity.resources.displayMetrics.density
        fun tapAboveEdge(distanceDp: Int) = drawing.performTouchInput {
            val scale = minOf(width * .93f / 4f,height * .9f / 2.4f)
            val bottom = height / 2f + 1.2f * scale
            click(androidx.compose.ui.geometry.Offset(width/2f, bottom - distanceDp * density))
        }
        tapAboveEdge(40)
        app.settle()
        assertEquals(mid(3),runBlocking { s.book() }.items.single().at)
        app.onNodeWithText(text(R.string.map_move_hint)).assertExists()

        tapAboveEdge(5)
        selectedFernAt("Gulvmåtten")
        assertEquals(mid(4),runBlocking { s.book() }.items.single().at)
        tap(text(R.string.map_undo))
        selectedFernAt("Desk")
        assertEquals(mid(3),runBlocking { s.book() }.items.single().at)
    }

    @Test fun aSyncedGrowLightActuallyDrawsOneSmallSignForTwoHangingPlants() {
        val space=MainSpaces.collection
        val hook=RawRecord.read(space,"places",
            """{"id":"${mid(4)}","roomId":"${mid(1)}","name":"Hook","map":{"kind":"Hanging","wall":"Back","width":1.6,"x":0.5,"raised":1.4}}""")
        fun plant(n:Int)=RawRecord.read(space,"plants","""{"id":"${mid(n)}","nickname":"Fern $n","placeId":"${mid(4)}"}""")
        val revision=mountedMap(listOf(mapRoom(1,"Hall"),hook,plant(8),plant(9)))
        tap(text(R.string.map_view_wall))
        tap(text(R.string.map_colour_light))
        waitFor(text(R.string.map_light_none))
        val canvas=app.onNodeWithContentDescription("Map of Hall")
        data class Pixels(val width:Int,val height:Int,val argb:IntArray)
        fun pixels():Pixels {
            val source=canvas.performScrollTo().captureToImage().asAndroidBitmap()
            val bitmap=checkNotNull(source.copy(android.graphics.Bitmap.Config.ARGB_8888,false))
            val w=bitmap.width; val h=bitmap.height; val data=IntArray(w*h)
            bitmap.getPixels(data,0,w,0,0,w,h)
            return Pixels(w,h,data)
        }
        val before=pixels()
        val installed=app.activity.application as StiklingApplication
        val lamp=RawRecord.read(space,"growLights","""{"id":"${mid(98)}","placeId":"${mid(4)}","name":"Window lamp","updatedAt":"2026-12-28T12:15:00Z"}""")
        runBlocking { installed.records.open().saveFromServer(listOf(ServerCopy(lamp,null))) }
        app.runOnIdle { revision.longValue++ }
        waitFor(text(R.string.map_under_grow_light,"Window lamp"))
        val after=pixels()
        assertEquals(before.width,after.width); assertEquals(before.height,after.height)
        var left=after.width; var top=after.height; var right=-1; var bottom=-1; var different=0
        for(i in after.argb.indices) if(before.argb[i]!=after.argb[i]){
            val x=i%after.width; val y=i/after.width
            left=minOf(left,x); top=minOf(top,y); right=maxOf(right,x); bottom=maxOf(bottom,y); different++
        }
        val oneSign=24f*app.activity.resources.displayMetrics.density+2
        assertTrue("The visible drawing, not just the list text, must change",different>=3)
        assertTrue("Only one spot sign, not one on each plant",right-left+1<=oneSign && bottom-top+1<=oneSign)
    }
}
