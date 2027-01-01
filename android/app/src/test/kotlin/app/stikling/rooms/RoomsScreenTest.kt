package app.stikling.rooms

import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasText
import app.stikling.R
import app.stikling.Restart
import app.stikling.scrollFar
import app.stikling.assertKept
import app.stikling.awaitNode
import app.stikling.settle
import app.stikling.core.storage.RecordStore
import kotlinx.coroutines.CompletableDeferred
import androidx.compose.ui.test.assertIsDisplayed
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.account.Login
import app.stikling.core.sync.CollectionRole
import app.stikling.round.RoomRoundOrigin
import app.stikling.round.RoundRequest
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w393dp-h852dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoomsScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val space = RecordSpace(RecordOwner.Collection, "collection")

    private fun store(vararg records: Pair<String, String>): MemoryRecordStore {
        val store = MemoryRecordStore()
        runBlocking {
            store.saveLocal(records.map { (kind, json) -> RawRecord.read(space, kind, json) })
        }
        return store
    }

    private fun show(store: MemoryRecordStore, language: String, openPage: ((String) -> Unit)? = null,
        access: RoomsAccess? = null, onBack: () -> Unit = {}) {
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    RoomsScreen(CollectionView(space), openStore = { store }, language = language, onBack = onBack,
                        openPage = openPage, access = access)
                }
            }
        }
    }

    private fun waitFor(text: String) {
        app.waitUntil(5_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private val livingRoom = """{"id":"abcdef00-1234-4567-89ab-000000000001","name":"Living room","createdAt":"2026-10-02T12:00:00.1234567+00:00"}"""
    private val shelf = """{"id":"abcdef00-1234-4567-89ab-000000000002","name":"Shelf","roomId":"abcdef00-1234-4567-89ab-000000000001","createdAt":"2026-10-03T12:00:00.1234567+00:00"}"""
    private val bedroom = """{"id":"abcdef00-1234-4567-89ab-000000000003","name":"Bedroom","createdAt":"2026-10-04T12:00:00.1234567+00:00"}"""
    private val fern = """{"id":"abcdef00-1234-4567-89ab-000000000010","nickname":"Fern","placeId":"abcdef00-1234-4567-89ab-000000000001"}"""
    private val fig = """{"id":"abcdef00-1234-4567-89ab-000000000011","nickname":"Fig","placeId":"abcdef00-1234-4567-89ab-000000000002"}"""

    @Test
    fun theListShowsRoomsSpotsAndCounts() {
        show(store("places" to livingRoom, "places" to shelf, "places" to bedroom, "plants" to fern, "plants" to fig), "en")

        waitFor("Living room")
        app.onNodeWithText("Shelf").assertExists()
        app.onNodeWithText("Bedroom").assertExists()
        // The room counts what stands in it and in its spots, the spot only its own
        app.onNodeWithText("2 plants").assertExists()
        app.onNodeWithText("1 plant").assertExists()
        app.onNodeWithText("empty").assertExists()
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-rDK-w360dp-h720dp", fontScale = 2f)
    fun anOldRoomHasAClickableNameAndDateWithLargeDanishText() {
        val old = livingRoom.dropLast(1) + ""","leftOn":"2026-12-03"}"""
        show(store("places" to old), "da")
        waitFor("Før flytningen")
        val row = hasText("Living room") and hasText("Flyttet fra den 3. dec. 2026")
        app.onNode(hasScrollToNodeAction()).performScrollToNode(row)
        app.onNode(row).assertIsDisplayed().assertHasClickAction().performClick()
        waitFor("Fra før flytningen, flyttet fra den 3. dec. 2026")
        app.onNodeWithText("Brug dette rum igen").assertDoesNotExist()
    }

    @Test
    fun theListHasAWayBack() {
        var back = 0
        show(store("places" to livingRoom), "en") { back++ }

        waitFor("Living room")
        app.onNodeWithText("Back").performClick()
        assertEquals(1, back)
    }

    @Test
    fun tappingARoomOpensItsPageAndBackReturnsToTheList() {
        show(
            store(
                "places" to livingRoom, "places" to shelf, "places" to bedroom,
                "plants" to fern, "plants" to fig,
            ),
            "en",
        )

        waitFor("Living room")
        app.onNodeWithText("Living room").performClick()

        waitFor("Fern")
        app.onNodeWithText("Fig").assertExists()
        app.onNodeWithText("Shelf").assertExists()
        app.onNodeWithText("Back").assertExists()

        app.onNodeWithText("Back").performClick()
        app.waitUntil(5_000) { app.onAllNodesWithText("Fern").fetchSemanticsNodes().isEmpty() }
        app.onNodeWithText("Bedroom").assertExists()
        app.onNodeWithText("Living room").assertExists()
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-rDK-w900dp-h640dp-night")
    fun danishOnAWideDarkScreen() {
        val stue = """{"id":"abcdef00-1234-4567-89ab-000000000001","name":"Stue","createdAt":"2026-10-02T12:00:00.1234567+00:00"}"""
        val hylde = """{"id":"abcdef00-1234-4567-89ab-000000000002","name":"Hylde","roomId":"abcdef00-1234-4567-89ab-000000000001","createdAt":"2026-10-03T12:00:00.1234567+00:00"}"""
        val fred = """{"id":"abcdef00-1234-4567-89ab-000000000010","nickname":"Fred","placeId":"abcdef00-1234-4567-89ab-000000000001"}"""
        show(store("places" to stue, "places" to hylde, "plants" to fred), "da")

        waitFor("Stue")
        app.onNodeWithText("Rum").assertExists()
        app.onNodeWithText("Hylde").assertExists()
        app.onNodeWithText("1 plante").assertExists()
        app.onNodeWithText("tom").assertExists()
    }

    private fun room(n: Int) = hasText("Room $n", substring = true)

    /** Forty rooms, with enough plants in the first and the last to scroll their pages. */
    private fun manyRooms(): MemoryRecordStore {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"
        val rooms = (10..49).map { "places" to """{"id":"${id(it)}","name":"Room $it","createdAt":"2026-10-02T12:00:00Z"}""" }
        val plants = listOf(10, 49).flatMap { at ->
            (10..39).map { "plants" to """{"id":"${id(at * 100 + it)}","nickname":"Plant $it","placeId":"${id(at)}"}""" }
        }
        return store(*(rooms + plants).toTypedArray())
    }

    @Test
    fun aRoomOpensAtItsTopAndBackReturnsToWhereTheListWas() {
        show(manyRooms(), "en")
        app.awaitNode(room(10))
        val far = app.scrollFar(room(10), room(49))

        app.onNode(far).performClick()

        app.awaitNode(hasText("Plant 10", substring = true))
        app.onNodeWithText("Back").assertIsDisplayed().performClick()
        app.assertKept(far)
    }

    @Test
    fun theListStaysWhereItWasWhenThePageStartsOver() {
        val records = manyRooms()
        var gate = CompletableDeferred(Unit)
        val openStore: suspend () -> RecordStore = { gate.await(); records }
        val view = CollectionView(space)
        val restart = Restart(app)
        restart.show { RoomsScreen(view, openStore = openStore, language = "en", onBack = {}) }
        app.awaitNode(room(10))
        val far = app.scrollFar(room(10), room(49))

        // The records are held back, so the page is drawn without them first
        gate = CompletableDeferred()
        restart.stop()
        restart.start()
        app.settle()
        gate.complete(Unit)

        app.assertKept(far)
    }

    /** Opens the living room's page and unfolds its About section. */
    private fun openAbout(store: MemoryRecordStore, openPage: ((String) -> Unit)?, access: RoomsAccess? = null) {
        show(store, "en", openPage = openPage, access = access)
        waitFor("Living room")
        app.onNodeWithText("Living room").performClick()
        waitFor("Fern")
        app.onNodeWithText("About the room").performClick()
        waitFor(app.activity.getString(R.string.room_readings_readings_hint, "Living room"))
        waitFor("Readings")
    }

    @Test
    fun roundLauncherUsesTheCurrentRoleAndCollectionEvenBetweenDrawingAndTapping() {
        val login = Login("test-person")
        val owner = ActiveRecords(login, "test-person", "test-room-collection", CollectionRole.Editor)
        val opened = mutableListOf<RoundRequest>()
        val start: (RoundRequest) -> Unit = { opened += it }
        for (person in listOf(ActiveRecords(), owner, owner.copy(role = CollectionRole.Helper))) {
            var current = person
            val launch = checkNotNull(roomRoundStarter(person.space, person, start) { current })
            val before = opened.size
            launch("place")
            assertEquals(RoundRequest.Room("place", origin = RoomRoundOrigin.RoomPage), opened.last())
            current = owner.copy(role = CollectionRole.Viewer)
            launch("place")
            current = owner.copy(collectionId = "different")
            launch("place")
            assertEquals(before + 1, opened.size)
        }
        val viewer = owner.copy(role = CollectionRole.Viewer)
        assertEquals(null, roomRoundStarter(viewer.space, viewer, start) { viewer })
        assertEquals(null, roomRoundStarter(owner.copy(collectionId = "different").space, owner, start) { owner })
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-rDK-w360dp-h720dp", fontScale = 2f)
    fun aHelperCanStartJustTheChosenSpotAndAViewerCanStillOpenItsPlant() {
        val records = store("places" to livingRoom, "places" to shelf, "plants" to fig)
        val ids = mutableListOf<String>()
        val links = mutableListOf<String>()
        val mayLog = androidx.compose.runtime.mutableStateOf(true)
        val restart = Restart(app)
        restart.show {
            RoomsScreen(CollectionView(space), openStore = { records }, language = "da", onBack = {},
                openPage = { links += it }, startRound = if (mayLog.value) ({ ids += it }) else null)
        }
        waitFor("Shelf")
        app.onNodeWithText("Shelf").performClick()
        waitFor("Gå runden")
        app.onNodeWithText("Gå runden").assertHasClickAction().performClick()
        assertEquals(listOf("abcdef00-1234-4567-89ab-000000000002"), ids)
        app.runOnIdle { mayLog.value = false }
        restart.turn()
        waitFor("Fig")
        app.onNodeWithText("Gå runden").assertDoesNotExist()
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Fig"))
        app.onNodeWithText("Fig").assertHasClickAction().performClick()
        assertEquals(listOf("plant:abcdef00-1234-4567-89ab-000000000011"), links)
    }

    @Test
    fun theToolRowsOpenTheRightPagesForAViewer() {
        val opened = mutableListOf<String>()
        openAbout(store("places" to livingRoom, "plants" to fern), { opened.add(it) })

        app.onNodeWithText("Readings").performScrollTo().assertIsDisplayed().performClick()
        app.onNodeWithText("Grow lights").performScrollTo().assertIsDisplayed().performClick()
        app.onNodeWithText("Shelf photos").performScrollTo().assertIsDisplayed().performClick()

        assertEquals(
            listOf(
                "readings:abcdef00-1234-4567-89ab-000000000001",
                "lights:abcdef00-1234-4567-89ab-000000000001",
                "shelf:abcdef00-1234-4567-89ab-000000000001",
            ),
            opened,
        )
    }

    @Test
    fun theToolRowsOpenTheRightPagesForAnEditor() {
        val opened = mutableListOf<String>()
        val editor = RoomsAccess(ActiveRecords(), isCurrent = { true }, saved = {})
        openAbout(store("places" to livingRoom, "plants" to fern), { opened.add(it) }, access = editor)

        app.onNodeWithText("Readings").performScrollTo().performClick()
        app.onNodeWithText("Grow lights").performScrollTo().performClick()
        app.onNodeWithText("Shelf photos").performScrollTo().performClick()

        assertEquals(
            listOf(
                "readings:abcdef00-1234-4567-89ab-000000000001",
                "lights:abcdef00-1234-4567-89ab-000000000001",
                "shelf:abcdef00-1234-4567-89ab-000000000001",
            ),
            opened,
        )
    }

    @Test
    fun withoutOpenPageTheToolRowsAreNotThere() {
        show(store("places" to livingRoom, "plants" to fern), "en")
        waitFor("Living room")
        app.onNodeWithText("Living room").performClick()
        waitFor("Fern")
        app.onNodeWithText("About the room").performClick()
        // The switch comes after the tool rows. With nobody to edit and no note, there is no note heading to wait for.
        waitFor("Outdoors")

        app.onNodeWithText("Readings").assertDoesNotExist()
        app.onNodeWithText("Grow lights").assertDoesNotExist()
        app.onNodeWithText("Shelf photos").assertDoesNotExist()
    }
}
