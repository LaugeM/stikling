package app.stikling.rooms

import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.rooms.Shade
import app.stikling.core.rooms.lightCheckFields
import app.stikling.core.rooms.SunHours
import androidx.compose.runtime.CompositionLocalProvider
import app.stikling.settings.LocalUnits
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.rooms.WindowDistance
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.reachItem
import app.stikling.awaitUiSignal
import app.stikling.pressBackInSheet
import app.stikling.storage.contract.MemoryRecordStore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private val space = MainSpaces.collection

private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

private fun record(kind: String, json: String) = RawRecord.read(space, kind, json)

private fun room(n: Int, name: String, extra: String = "") =
    record("places", """{"id":"${id(n)}","name":"$name","future":"stays"$extra}""")

/** Counts the writes, and can hold them back or fail them. */
private class GatedStore(private val inner: MemoryRecordStore) : RecordStore by inner {
    val saves = AtomicInteger()
    var gate: CompletableDeferred<Unit>? = null
    var fails = false

    override suspend fun saveLocal(records: List<RawRecord>) {
        saves.incrementAndGet()
        gate?.await()
        if (fails) error("The database failed")
        inner.saveLocal(records)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoomsEditTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val memory = MemoryRecordStore()
    private val store = GatedStore(memory)
    private var current = true
    private var sent = 0
    private var revision by mutableLongStateOf(0)

    @After
    fun release() {
        store.gate?.complete(Unit)
    }

    private fun show(vararg records: RawRecord, role: CollectionRole? = null, edits: Boolean = true, feet: Boolean = false,
        openStore: suspend () -> RecordStore = { store }) {
        runBlocking { if (records.isNotEmpty()) memory.saveLocal(records.toList()) }
        val owner = ActiveRecords(role = role)
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalUnits provides PlantFormUnits(inches = feet)) {
                        RoomsScreen(
                            CollectionView(space, revision), openStore = openStore, language = "en", onBack = {},
                            access = if (edits) RoomsAccess(owner, { current }, { sent++ }) else null,
                        )
                    }
                }
            }
        }
    }

    /** Another device's change, as a sync brings it. */
    private fun sync(record: RawRecord) {
        runBlocking { memory.saveLocal(listOf(record)) }
        revision++
    }

    private fun waitFor(text: String) {
        app.waitUntil(5_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForGone(text: String) {
        app.waitUntil(5_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }
    }

    private fun places(): List<JsonObject> = runBlocking { memory.list(space, "places") }.map { it.data }

    private fun named(name: String) = places().single { it.text("name") == name }

    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    private fun field(label: String) = app.onNode(hasSetTextAction() and hasText(label))

    /** The readings load late and move what is below them, so a tap at a place on the screen can miss. */
    private fun SemanticsNodeInteraction.press() = performSemanticsAction(SemanticsActions.OnClick)

    private fun openPage(name: String) {
        waitFor(name)
        app.onNodeWithText(name).performClick()
    }

    private fun openMenu(name: String) {
        app.waitUntil(5_000) {
            app.onAllNodes(androidx.compose.ui.test.hasContentDescription("More about $name"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        app.onNodeWithContentDescription("More about $name").performClick()
    }

    private fun openAbout(title: String = "About the room") {
        waitFor(title)
        app.onNodeWithText(title).performScrollTo().press()
    }

    private fun openLightCheck(roomName: String) {
        openPage(roomName)
        openAbout()
        // The readings load asynchronously and move the button when their section appears.
        waitFor(app.activity.getString(R.string.room_readings_readings_hint, roomName))
        app.onNodeWithText("Do the light check").performScrollTo().press()
        waitFor("Over 4 hours")
    }

    @Test
    fun anEditorCanBringBackTheOnlyRoomAndItsSpotsInOneSave() {
        val settings = RawRecord.read(MainSpaces.person, "settings", """{"id":"${id(50)}","dates":"YearFirst"}""")
        runBlocking { memory.saveLocal(listOf(settings)) }
        show(
            room(1, "Office", ""","leftOn":"2026-12-03" """),
            room(2, "Sill", ""","roomId":"${id(1)}","leftOn":"2026-12-03" """),
            record("plants", """{"id":"${id(11)}","nickname":"Fern","placeId":"${id(2)}"}"""),
        )
        waitFor("Before the move")
        app.onNodeWithText("Left 2026-12-03").assertExists()
        app.onNodeWithText("Sill").assertDoesNotExist()
        openPage("Office")
        waitFor("From before the move, left 2026-12-03")
        app.onNodeWithText("Fern").assertExists()
        openMenu("Office")
        app.onNodeWithText("Order for going round").assertDoesNotExist()
        app.onNodeWithText("Remove the room").assertDoesNotExist()
        app.pressBackInSheet()
        app.onNodeWithText("Use this room again").performClick()
        waitForGone("Use this room again")
        assertEquals(1, store.saves.get())
        assertEquals(1, sent)
        for (place in places()) {
            assertEquals(JsonNull, place["leftOn"])
            assertEquals("stays", place.text("future"))
        }
        openMenu("Office")
        waitFor("Order for going round")
    }

    @Test
    fun aRemoveQuestionForStudyNeverTurnsIntoAnOfferToDeleteOffice() {
        show(room(1, "Study"), room(2, "Office"))
        openPage("Study")
        openMenu("Study")
        app.onNodeWithText("Remove the room").performClick()
        waitFor("Remove Study?")

        sync(room(1, "Study", ""","mergedIntoId":"${id(2)}","deletedAt":"2026-10-25T10:00:00Z" """))

        waitForGone("Remove")
        app.onNodeWithText("Remove Office?").assertDoesNotExist()
        assertNull(named("Office").text("deletedAt"))
        assertEquals(0, store.saves.get())
    }

    @Test
    fun anOldRoomWithNoSpotsOrPlantsCanBeRemoved() {
        show(room(1, "Office", ""","leftOn":"2026-12-03" """))
        openPage("Office")
        openMenu("Office")
        app.onNodeWithText("Remove the room").performClick()
        app.onNodeWithText("Remove").performClick()
        waitFor("No rooms yet.")
        assertNotEquals(null, named("Office").text("deletedAt"))
    }

    @Test
    fun onlyFormerRoomsShowTheEmptyStartAndKeepThemWithTheirDays() {
        show(room(1, "Office", ""","leftOn":"2026-12-03" """))
        // The page still starts with the empty section, since the home has no rooms now
        waitFor("No rooms yet.")
        waitFor("Before the move")
        waitFor("Left 3 Dec 2026")
        app.onNodeWithText("Office").assertExists()
    }

    @Test
    fun aReaderSeesTheDayOnAnOldRoomAndItsUnmarkedSpot() {
        show(
            room(1, "Office", ""","leftOn":"2026-12-03" """),
            room(2, "Sill", ""","roomId":"${id(1)}" """),
            room(3, "Kitchen"),
            edits = false,
        )
        waitFor("Left 3 Dec 2026")
        app.onNodeWithText("Kitchen").assertExists()
        openPage("Office")
        waitFor("From before the move, left 3 Dec 2026")
        app.onNodeWithText("Use this room again").assertDoesNotExist()
        openPage("Sill")
        waitFor("Office / Sill")
        app.onNodeWithText("From before the move, left 3 Dec 2026").assertExists()
        app.onNodeWithText("Use this room again").assertDoesNotExist()
        assertEquals(0, store.saves.get())
    }

    @Test
    fun theFirstRoomIsAddedWithoutAnAccountAndItsPageOpens() {
        show()
        waitFor("Add a room")
        app.onNodeWithText("Add a room").performClick()
        app.onNodeWithText("Save").assertIsNotEnabled()
        field("New room").performTextInput("  Living room ")
        app.onNodeWithText("Save").performClick()

        waitFor("Nothing stands here yet.")
        val saved = places().single()
        assertEquals("Living room", saved.text("name"))
        assertEquals(JsonNull, saved["roomId"])
        assertEquals(JsonNull, saved["deletedAt"])
        assertEquals("false", saved.text("outdoors"))
        assertEquals(saved.text("createdAt"), saved.text("updatedAt"))
        assertEquals(1, sent)
    }

    @Test
    fun aRoomNameInUseSaysSoAndKeepsWhatWasTyped() {
        show(room(1, "Office"), room(2, "Bedroom"))
        waitFor("Add a room")
        app.onNodeWithText("Add a room").performClick()
        field("New room").performTextInput("office")
        app.onNodeWithText("Save").performClick()

        waitFor("Office is already there.")
        field("New room").assert(hasText("office"))
        assertEquals(0, store.saves.get())
    }

    @Test
    fun aSpotIsAddedInTheRoom() {
        show(room(1, "Office"))
        openPage("Office")
        openMenu("Office")
        // The empty room has a button for it too, so this takes the row in the menu
        app.onNode(hasText("Add a spot") and hasAnyAncestor(isDialog())).performClick()
        field("New spot in Office").performTextInput("Sill")
        app.onNodeWithText("Save").performClick()

        waitForGone("New spot in Office")
        waitFor("Sill")
        assertEquals(id(1), named("Sill").text("roomId"))
    }

    @Test
    fun renamingKeepsUnknownFieldsAndARefusedNameStaysInTheBox() {
        show(room(1, "Office"))
        openPage("Office")
        openMenu("Office")
        app.onNodeWithText("Rename").performClick()
        field("New name for Office").performTextReplacement("  ")
        app.onNodeWithText("Save").assertIsNotEnabled()
        field("New name for Office").performTextReplacement("One / two")
        app.onNodeWithText("Save").performClick()
        waitFor("Couldn't rename: A room's name can't have a / in it, since that's what goes between a room and a spot.")
        field("New name for Office").assert(hasText("One / two"))
        assertEquals(0, store.saves.get())

        field("New name for Office").performTextReplacement("Study")
        app.onNodeWithText("Save").performClick()

        waitForGone("New name for Office")
        waitFor("Study")
        assertEquals("stays", places().single().text("future"))
        assertNotEquals(null, places().single().text("updatedAt"))
    }

    @Test
    fun typingInTheRenameBoxGoesOnAfterTheName() {
        show(room(1, "Office"))
        openPage("Office")
        openMenu("Office")
        app.onNodeWithText("Rename").performClick()
        field("New name for Office").performTextInput(" two")
        field("New name for Office").performTextInput("!")
        app.onNodeWithText("Save").performClick()

        waitForGone("New name for Office")
        assertEquals("Office two!", places().single().text("name"))
    }

    @Test
    fun twoRoomsBecomeOneOnlyAfterTheQuestion() {
        show(room(1, "Office", ""","notes":"Mine""""), room(2, "Study"), record("plants", """{"id":"${id(11)}","nickname":"Fern","placeId":"${id(1)}"}"""))
        openPage("Office")
        openMenu("Office")
        app.onNodeWithText("Rename").performClick()
        field("New name for Office").performTextReplacement("study")
        app.onNodeWithText("Save").performClick()

        val ask = "There is already a place called Study. Merge them? Everything in Office will then stand in Study."
        waitFor(ask)
        assertEquals(0, store.saves.get())
        app.onNodeWithText("Merge").performClick()

        waitForGone(ask)
        waitFor("Study")
        waitFor("Fern")
        val gone = places().single { it.text("id") == id(1) }
        assertEquals(id(2), gone.text("mergedIntoId"))
        assertNotEquals(null, gone.text("deletedAt"))
        assertEquals("Mine", named("Study").text("notes"))
        // The plant still points at the room it stood in, and is followed to the other one
        assertEquals(id(1), runBlocking { memory.list(space, "plants") }.single().data.text("placeId"))
    }

    @Test
    fun cancellingTheMergeWritesNothing() {
        show(room(1, "Office"), room(2, "Study"))
        openPage("Office")
        openMenu("Office")
        app.onNodeWithText("Rename").performClick()
        field("New name for Office").performTextReplacement("Study")
        app.onNodeWithText("Save").performClick()
        waitFor("Merge")
        app.onNodeWithText("Cancel").performClick()

        waitFor("Rename")
        assertEquals(0, store.saves.get())
    }

    @Test
    fun removingAsksFirstAndTakesTheSpotPageBackToItsRoom() {
        show(room(1, "Office"), room(2, "Sill", ""","roomId":"${id(1)}""""))
        openPage("Sill")
        openMenu("Office / Sill")
        app.onNodeWithText("Remove the spot").performClick()
        app.onNodeWithText("Remove Office / Sill?").assertExists()
        assertEquals(0, store.saves.get())
        app.onNodeWithText("Remove").performClick()

        waitForGone("Office / Sill")
        waitFor("Office")
        assertNotEquals(null, named("Sill").text("deletedAt"))
        assertNull(named("Office").text("deletedAt"))
    }

    @Test
    fun aRoomWithAPlantIsNotOfferedForRemoval() {
        show(room(1, "Office"), record("plants", """{"id":"${id(11)}","nickname":"Fern","placeId":"${id(1)}"}"""))
        openPage("Office")
        openMenu("Office")
        waitFor("Order for going round")

        app.onNodeWithText("Remove the room").assertDoesNotExist()
    }

    @Test
    fun aDeadPlantStillKeepsItsRoomAndTheSheetSaysWhy() {
        show(
            room(1, "Office"),
            record("plants", """{"id":"${id(11)}","nickname":"Fern","placeId":"${id(1)}","status":"Died"}"""),
        )
        openPage("Office")
        openMenu("Office")
        app.onNodeWithText("Remove the room").performClick()
        app.onNodeWithText("Remove").performClick()

        waitFor("Couldn't remove it: Office still has something in it.")
        assertNull(named("Office").text("deletedAt"))
        assertEquals(0, store.saves.get())
    }

    @Test
    fun aWindowChipKeepsTheOtherDevicesDirectionsEvenBeforeTheScreenRedraws() {
        show(room(1, "Office", ""","windows":["North"] """))
        openPage("Office")
        openAbout()
        waitFor("North window")
        // The pull has finished, but its notification has not reached the open page.
        runBlocking { memory.saveLocal(listOf(room(1, "Office", ""","windows":["West","Skylight"] """))) }
        app.onNodeWithText("East").performScrollTo().press()
        waitFor("East and west windows")
        assertEquals("""["East","West","Skylight"]""", named("Office")["windows"].toString())
    }

    @Test
    fun theNoteWindowsLightAndSwitchesAreSaved() {
        show(room(1, "Balcony"))
        openPage("Balcony")
        openAbout()

        app.onNodeWithText("Add a note").performScrollTo().press()
        field("Note about Balcony").performTextInput(" Windy ")
        app.onNodeWithText("Save").performScrollTo().press()
        waitFor("Windy")
        app.waitUntil(5_000) { named("Balcony").text("notes") == "Windy" }

        app.onNodeWithText("South").performScrollTo().press()
        waitFor("South window")
        app.onNodeWithText("West").performScrollTo().press()
        waitFor("South and west windows")
        assertEquals("""["South","West"]""", named("Balcony")["windows"].toString())

        app.onNodeWithText("Outdoors").performScrollTo().press()
        waitFor("Frost free")
        app.onNodeWithText("Frost free").performScrollTo().press()
        app.waitUntil(5_000) { named("Balcony").text("frostFree") == "true" }
        assertEquals("true", named("Balcony").text("outdoors"))

        app.onNodeWithText("Do the light check").performScrollTo().press()
        app.onNodeWithText("Over 4 hours").performClick()
        app.onNodeWithText("At the window").performScrollTo().press()
        app.onNodeWithText("Some").performScrollTo().press()
        app.onNodeWithText("Light check: looks like bright indirect light.").performScrollTo().assertExists()
        app.onNodeWithText("Save").performScrollTo().press()
        app.waitUntil(5_000) { named("Balcony").text("inTheWay") == "Some" }
        assertEquals("OverFour", named("Balcony").text("sunHours"))
        assertEquals("AtWindow", named("Balcony").text("fromWindow"))
        assertEquals("stays", named("Balcony").text("future"))
    }

    @Test
    fun theOrderForGoingRoundIsMovedSavedAndPutBack() {
        val readingUsual = CompletableDeferred<Unit>()
        val finishRead = CompletableDeferred<Unit>()
        show(
            room(1, "Office"),
            record("plants", """{"id":"${id(11)}","nickname":"Aloe","placeId":"${id(1)}"}"""),
            record("plants", """{"id":"${id(12)}","nickname":"Basil","placeId":"${id(1)}"}"""),
            openStore = {
                if (store.saves.get() == 2) {
                    readingUsual.complete(Unit)
                    finishRead.await()
                }
                store
            },
        )
        openPage("Office")
        openMenu("Office")
        app.onNodeWithText("Order for going round").performClick()

        waitFor("The order you walk through Office when you go round it. Drag a handle, or use the arrows.")
        app.onNodeWithText("Save").assertIsNotEnabled()
        app.onNodeWithText("Cancel").assertIsEnabled()
        app.onNodeWithContentDescription("Move Basil up").performClick()
        app.onNodeWithText("Cancel").assertExists()
        app.onNodeWithText("Save").assertIsEnabled()
        app.onNodeWithText("Save").performClick()

        waitFor("The order is saved.")
        app.onNodeWithText("Cancel").assertIsEnabled()
        assertEquals("""["${id(12)}","${id(11)}"]""", named("Office")["roundOrder"].toString())

        waitFor("Use the usual order")
        try {
            app.onNodeWithText("Use the usual order").performClick()
            app.awaitUiSignal("The page is read again after the save", 5_000) { readingUsual.isCompleted }
            assertEquals(JsonNull, named("Office")["roundOrder"])
            // The write is durable, but Cancel is still beside the old button until the page rereads it.
            app.onNodeWithText("Back to the usual order.").assertDoesNotExist()
        } finally {
            finishRead.complete(Unit)
        }
        waitFor("Back to the usual order.")
        app.onNodeWithText("Use the usual order").assertDoesNotExist()
        app.onNodeWithText("Cancel").assertIsEnabled().performClick()
        waitFor("Office")
        app.onNodeWithContentDescription("More about Office").assertExists()
        app.onNodeWithText("Order for going round").assertDoesNotExist()
    }

    private fun backAsksAndKeepsThenLeaves(gone: String) {
        app.pressBackInSheet()
        waitFor("Leave without saving?")
        app.onNodeWithText("Keep editing").performClick()
        waitForGone("Leave without saving?")
        app.onNodeWithText(gone).assertExists()
        app.pressBackInSheet()
        waitFor("Leave without saving?")
        app.onNodeWithText("Leave").performClick()
        waitForGone(gone)
        assertEquals(0, store.saves.get())
    }

    @Test
    fun backAsksBeforeANewRoomOrNameIsDropped() {
        show(room(1, "Office"))
        waitFor("Add a room")
        app.onNodeWithText("Add a room").performClick()
        app.pressBackInSheet()
        waitForGone("New room")

        app.onNodeWithText("Add a room").performClick()
        field("New room").performTextInput("Hall")
        backAsksAndKeepsThenLeaves("New room")

        openPage("Office")
        openMenu("Office")
        app.onNodeWithText("Rename").performClick()
        app.pressBackInSheet()
        waitForGone("New name for Office")
        openMenu("Office")
        app.onNodeWithText("Rename").performClick()
        field("New name for Office").performTextReplacement("Study")
        backAsksAndKeepsThenLeaves("New name for Office")
    }

    @Test
    fun backAsksBeforeTheAnswersOfTheLightCheckAreDropped() {
        show(room(1, "Balcony"))
        openLightCheck("Balcony")
        waitFor("Some")
        app.onNodeWithText("Some").performScrollTo().press()
        backAsksAndKeepsThenLeaves("Some")
    }

    @Test
    fun aNameThatWasNotTouchedFollowsTheOneFromAnotherDevice() {
        show(room(1, "Office"))
        openPage("Office")
        openMenu("Office")
        app.onNodeWithText("Rename").performClick()
        sync(room(1, "Study"))
        waitFor("New name for Study")
        field("New name for Study").assert(hasText("Study"))
        app.pressBackInSheet()
        waitForGone("New name for Study")
        app.onNodeWithText("Leave without saving?").assertDoesNotExist()
        assertEquals(0, store.saves.get())
    }

    @Test
    @Config(qualifiers = "da-rDK-w392dp-h854dp", fontScale = 2f)
    fun roomLightCheckUsesFeetButSavesTheSameDistance() {
        show(room(1, "Altan"), feet = true)
        openPage("Altan")
        app.reachItem("about", 10_000)
        openAbout("Om rummet")
        app.reachItem("about-content", 10_000)
        app.onNodeWithText("Lav lystjekket").performScrollTo().press()
        waitFor("Under 3 fod")
        app.onNodeWithText("1 til 2 m").assertDoesNotExist()
        app.onNodeWithText("3 til 6 fod").performScrollTo().press()
        app.onNodeWithText("Gem").performScrollTo().press()
        waitForGone("Under 3 fod")
        assertEquals("OneToTwoMetres", named("Altan").text("fromWindow"))
        assertEquals("stays", named("Altan").text("future"))
    }

    @Test
    fun aDeletedRoomKeepsItsOwnThreeLightAnswersUntilTheSameRoomReturns() = roomLightAfterPull(merged = false)

    @Test
    fun aLateMergeCannotSaveTheOpenRoomsLightAnswersOnTheNewRoom() = roomLightAfterPull(merged = true)

    private fun roomLightAfterPull(merged: Boolean) {
        val office = room(1, "Office")
        val hall = room(2, "Hall", ""","sunHours":"None" """)
        show(office, hall, feet = merged)
        openLightCheck("Office")
        val picks = listOf("Over 4 hours", if (merged) "3 to 6 ft" else "1 to 2 m", "Nothing")
        for (pick in picks) app.onNodeWithText(pick).performScrollTo().press()
        val tombstone = if (merged) room(1, "Office", ""","deletedAt":"2026-12-10T07:30:00Z","mergedIntoId":"${id(2)}" """)
            else record("places", """{"id":"${id(1)}","deletedAt":"2026-12-10T07:30:00Z"}""")
        if (merged) {
            // No revision yet: the Save button is still enabled. Only the read under the write lock can refuse.
            runBlocking { memory.saveLocal(listOf(tombstone)) }
            app.onNodeWithText("Save").performScrollTo().press()
        } else sync(tombstone)

        val gone = "That room or spot is gone. Pick another one."
        waitFor(gone)
        val intro = app.activity.getString(R.string.rooms_light_intro, "Office")
        app.onNodeWithText(intro).assertExists()
        for (pick in picks) app.onNodeWithText(pick).assertIsSelected().assertIsNotEnabled()
        app.onNodeWithText("Save").assertIsNotEnabled()
        assertEquals(0, store.saves.get())
        assertEquals(hall.data, named("Hall"))
        if (merged) {
            backAsksAndKeepsThenLeaves(intro)
        } else {
            // When the exact same id comes back the person, not the refresh, chooses whether to save.
            sync(office)
            waitForGone(gone)
            app.onNodeWithText("Save").assertIsEnabled().performScrollTo().press()
            waitForGone(intro)
            val actual = named("Office")
            assertEquals(listOf("OverFour", "OneToTwoMetres", "Nothing"),
                listOf("sunHours", "fromWindow", "inTheWay").map { actual.text(it) })
            assertEquals(1, store.saves.get())
        }
        assertEquals(hall.data, named("Hall"))
    }

    @Test
    fun explicitlyClearingATypedRoomAnswerAsksBeforeReplacingANewerAnswer() = roomClearAfterPull(reselect = false)

    @Test
    fun choosingTheOriginalChipAfterARoomConflictSavesThatChipAndNotTheNewerRoomAnswer() = roomClearAfterPull(reselect = true)

    private fun roomClearAfterPull(reselect: Boolean) {
        show(room(1, "Office", if (reselect) ""","sunHours":"None" """ else ""))
        openLightCheck("Office")
        app.onNodeWithText("Over 4 hours").performScrollTo().press()
        sync(room(1, "Office", ""","sunHours":"UnderTwo","notes":"Windy","inTheWay":"FutureShade" """))
        waitFor("Windy")
        app.onNodeWithText("Clear the answers").performScrollTo().press()
        // The window distance arrives after Clear and before the locked write; nobody cleared it.
        val current = room(1, "Office", ""","sunHours":"UnderTwo","fromWindow":"AtWindow","notes":"Windy","inTheWay":"FutureShade" """)
        runBlocking { memory.saveLocal(listOf(current)) }
        app.onNodeWithText("Save").performScrollTo().press()
        waitFor("There is a newer version")
        assertEquals(current.data, named("Office"))
        assertEquals(0, store.saves.get())
        if (reselect) {
            app.onNodeWithText("None").performScrollTo().press()
            app.onNodeWithText("Save").performScrollTo().press()
            // The refreshed version card must now describe the chip, not the earlier empty answer.
            app.waitUntil(5_000) {
                app.onAllNodes(hasText("What you typed") and hasText("None")).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(current.data, named("Office"))
            app.onNodeWithText("The newer one").performScrollTo().press()
            app.onNode(hasText("None") and !hasText("What you typed") and hasClickAction()).performScrollTo().press()
            waitForGone("There is a newer version")
            app.onNodeWithText("Save").performScrollTo().press()
            waitFor("There is a newer version")
            assertEquals(current.data, named("Office"))
        }
        app.onNodeWithText("What you typed").performScrollTo().press()
        app.onNodeWithText("Save").performScrollTo().press()
        waitForGone("There is a newer version")
        val kept = named("Office")
        assertEquals(if (reselect) JsonPrimitive("None") else JsonNull, kept["sunHours"])
        for (f in listOf("notes", "fromWindow", "inTheWay", "future")) assertEquals(current.data[f], kept[f])
        assertEquals(1, store.saves.get())
    }

    @Test
    fun aLightAnswerThatChangedBeforeITouchedItCanBeSetBackDeliberately() {
        show(room(1, "Office", ""","sunHours":"None" """))
        openLightCheck("Office")
        sync(room(1, "Office", ""","sunHours":"OverFour","notes":"Windy" """))
        waitFor("Windy")
        app.onNodeWithText("Over 4 hours").assertIsSelected()
        app.onNodeWithText("None").performScrollTo().press()
        app.onNodeWithText("Save").performScrollTo().press()
        app.waitUntil(5_000) { named("Office").text("sunHours") == "None" }
        assertEquals("Windy", named("Office").text("notes"))
        assertEquals(1, store.saves.get())
    }

    @Test
    fun theLightCheckSavesOnlyWhatWasAnsweredHere() {
        show(room(1, "Balcony", ""","sunHours":"None","fromWindow":"OverTwoMetres""""))
        openLightCheck("Balcony")
        waitFor("Some")
        app.onNodeWithText("Some").performScrollTo().press()
        // The new note is on the page behind the sheet when the change has arrived
        sync(room(1, "Balcony", ""","sunHours":"OverFour","fromWindow":"AtWindow","notes":"Windy""""))
        waitFor("Windy")
        app.onNodeWithText("Save").performScrollTo().press()
        app.waitUntil(5_000) { named("Balcony").text("inTheWay") == "Some" }
        assertEquals("OverFour", named("Balcony").text("sunHours"))
        assertEquals("AtWindow", named("Balcony").text("fromWindow"))
    }

    @Test
    fun aNameThatWasPutBackFollowsTheOneFromAnotherDevice() {
        show(room(1, "Office"))
        openPage("Office")
        openMenu("Office")
        app.onNodeWithText("Rename").performClick()
        field("New name for Office").performTextReplacement("Hall")
        field("New name for Office").performTextReplacement("Office")
        sync(room(1, "Study"))
        waitFor("New name for Study")
        field("New name for Study").assert(hasText("Study"))
    }

    @Test
    fun savingANameThatWasNotTouchedLeavesTheOneFromAnotherDevice() {
        show(room(1, "Office"))
        openPage("Office")
        openMenu("Office")
        app.onNodeWithText("Rename").performClick()
        // The page hasn't read it yet
        runBlocking { memory.saveLocal(listOf(room(1, "Study"))) }
        app.onNodeWithText("Save").performClick()
        waitForGone("New name for Office")
        assertEquals("Study", places().single().text("name"))
        assertEquals(0, store.saves.get())
    }

    @Test
    fun theLightCheckGoesOverTheAnswersThatAreStoredAndNotThoseOnThePage() {
        show(room(1, "Balcony", ""","sunHours":"None","fromWindow":"OverTwoMetres""""))
        openLightCheck("Balcony")
        waitFor("Some")
        app.onNodeWithText("Some").performScrollTo().press()
        runBlocking { memory.saveLocal(listOf(room(1, "Balcony", ""","sunHours":"OverFour","fromWindow":"AtWindow""""))) }
        app.onNodeWithText("Save").performScrollTo().press()
        app.waitUntil(5_000) { named("Balcony").text("inTheWay") == "Some" }
        assertEquals(listOf("OverFour", "AtWindow"), listOf("sunHours", "fromWindow").map { named("Balcony").text(it) })
    }

    @Test
    fun anAnswerThatWasPutBackFollowsTheOneThatIsSaved() {
        val seen = lightCheckFields(room(1, "Office", ""","sunHours":"None","fromWindow":"AtWindow","inTheWay":"Some" """).data)
        val draft = LightDraft().edit(LightEdit.shade(Shade.Lots), seen).edit(LightEdit.shade(Shade.Some), seen)
        val newer = LightAnswers(SunHours.OverFour, WindowDistance.OverTwoMetres, Shade.Nothing)
        assertEquals(newer, draft.over(newer))
    }

    @Test
    fun aNoteThatWasChangedElsewhereTooIsAskedAbout() {
        show(room(1, "Office", ""","notes":"Draught""""))
        openPage("Office")
        openAbout()
        app.onNodeWithText("Edit").performScrollTo().press()
        field("Note about Office").performTextReplacement("Draught by the door")
        // The page hasn't read it yet
        runBlocking { memory.saveLocal(listOf(room(1, "Office", ""","notes":"Warm""""))) }
        app.onNodeWithText("Save").performScrollTo().press()

        waitFor("There is a newer version")
        assertEquals("Warm", named("Office").text("notes"))
        app.onNodeWithText("Warm").performScrollTo().assertExists()
        app.onNode(hasText("Draught by the door") and !hasSetTextAction()).performScrollTo().press()
        app.onNodeWithText("Save").performScrollTo().press()
        app.waitUntil(5_000) { named("Office").text("notes") == "Draught by the door" }
        assertEquals("stays", named("Office").text("future"))
    }

    @Test
    fun aRoomDeletedWhileItsNoteIsOpenCanComeBack() {
        show(room(1, "Office", ""","notes":"Draught""""))
        openPage("Office")
        openAbout()
        app.onNodeWithText("Edit").performScrollTo().press()
        field("Note about Office").performTextReplacement("Draught by the door")
        runBlocking { memory.saveLocal(listOf(room(1, "Office", ""","notes":"Draught","deletedAt":"2026-12-20T10:00:00Z""""))) }
        app.onNodeWithText("Save").performScrollTo().press()

        waitFor("This was deleted somewhere else")
        assertNotEquals(null, places().single().text("deletedAt"))
        app.onNodeWithText("Undo the deletion and save").performScrollTo().press()
        app.waitUntil(5_000) { named("Office").text("notes") == "Draught by the door" }
        assertNull(named("Office").text("deletedAt"))
        assertEquals("stays", named("Office").text("future"))
    }

    @Test
    fun aNameThatWasChangedElsewhereTooIsAskedAbout() {
        show(room(1, "Office"))
        openPage("Office")
        openMenu("Office")
        app.onNodeWithText("Rename").performClick()
        field("New name for Office").performTextReplacement("Hall")
        runBlocking { memory.saveLocal(listOf(room(1, "Study"))) }
        app.onNodeWithText("Save").performClick()

        waitFor("There is a newer version")
        assertEquals("Study", places().single().text("name"))
        assertEquals(0, store.saves.get())
    }

    @Test
    fun aDoubleTapSavesOnce() {
        store.gate = CompletableDeferred()
        show()
        waitFor("Add a room")
        app.onNodeWithText("Add a room").performClick()
        field("New room").performTextInput("Office")
        app.onNodeWithText("Save").performClick()
        app.waitForIdle()
        app.onNodeWithText("Save").performClick()
        app.waitForIdle()
        store.gate!!.complete(Unit)

        waitFor("Nothing stands here yet.")
        assertEquals(1, store.saves.get())
        assertEquals(1, places().size)
    }

    @Test
    fun aChangeOfCollectionBeforeTheWriteSavesNothing() {
        show(room(1, "Office"))
        openPage("Office")
        openAbout()
        waitFor(app.activity.getString(R.string.room_readings_readings_hint, "Office"))
        current = false
        app.onNodeWithText("Outdoors").performScrollTo().press()

        waitFor("Couldn't save that: Something went wrong. Try again.")
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
        app.onNodeWithText("Outdoors").assertIsOff()
    }

    @Test
    fun aDatabaseThatFailsShowsAnErrorAndKeepsTheNote() {
        store.fails = true
        show(room(1, "Office"))
        openPage("Office")
        openAbout()
        app.onNodeWithText("Add a note").performScrollTo().press()
        field("Note about Office").performTextInput("Draught")
        app.onNodeWithText("Save").performScrollTo().press()

        waitFor("Couldn't save that: Something went wrong. Try again.")
        field("Note about Office").assert(hasText("Draught"))
        assertNull(places().single().text("notes"))
        assertEquals(0, sent)
    }

    @Test
    fun aPersonWhoMayOnlyLookSeesNothingToChange() {
        show(room(1, "Office", ""","notes":"Draught","windows":["South"]"""), edits = false)
        waitFor("Office")
        app.onNodeWithText("Add a room").assertDoesNotExist()
        openPage("Office")
        openAbout()

        app.onNodeWithText("Draught").assertExists()
        app.onNodeWithText("South window").assertExists()
        app.onNodeWithText("Edit").assertDoesNotExist()
        app.onNodeWithText("Do the light check").assertDoesNotExist()
        app.onNodeWithText("South").assertDoesNotExist()
        app.onNodeWithText("Outdoors").assertIsNotEnabled()
        app.onNodeWithContentDescription("More about Office").assertDoesNotExist()
    }

    @Test
    fun aViewerNeverGetsAWrite() {
        runBlocking { memory.saveLocal(listOf(room(1, "Office"))) }
        val viewer = ActiveRecords(login = null, role = CollectionRole.Viewer)
        // Without a login the owner of the phone may edit, so a viewer is a signed in one
        val signedIn = viewer.copy(login = Login("synthetic"), personId = id(7), collectionId = id(8))
        val refused = runCatching {
            runBlocking {
                PlaceSession(store, RoomsAccess(signedIn, { true }, { sent++ }), Clock.System).add("Study", null)
            }
        }

        assertTrue(refused.isFailure)
        assertEquals(0, store.saves.get())
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assert(
        matcher: androidx.compose.ui.test.SemanticsMatcher,
    ) = assertExists().also { assertTrue(matcher.matches(fetchSemanticsNode())) }
}
