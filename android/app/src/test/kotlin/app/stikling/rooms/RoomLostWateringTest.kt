package app.stikling.rooms

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.today.BoardAction
import app.stikling.core.today.LostMode
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.BoardNotice
import app.stikling.today.LocalTodayButtons
import app.stikling.today.TodayButtonActions
import app.stikling.today.WaterPlace
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The lost-watering choice on the page of a room, opened from the dots, saves as on Today. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w393dp-h852dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoomLostWateringTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val space = RecordSpace(RecordOwner.Collection, "collection")

    /** Records the one command the choice saves, without the store Today's actions write through. */
    private class RecordingActions(override val owner: ActiveRecords) : TodayButtonActions {
        override var busy by mutableStateOf(false)
        override var notice by mutableStateOf<BoardNotice?>(null)
        val commands = mutableListOf<BoardAction>()
        override fun dismiss() { notice = null }
        override fun camera(type: SubjectType, id: String, name: String) = Unit
        override fun perform(
            day: LocalDate, action: BoardAction, name: String, next: String?, place: WaterPlace?, finished: (Boolean) -> Unit,
        ) {
            commands += action
            notice = BoardNotice("Watering counts from today.", day)
            finished(true)
        }
    }

    private val livingRoom =
        """{"id":"abcdef00-1234-4567-89ab-000000000001","name":"Living room","createdAt":"2026-10-02T12:00:00.1234567+00:00"}"""
    private val shelf =
        """{"id":"abcdef00-1234-4567-89ab-000000000002","name":"Shelf","roomId":"abcdef00-1234-4567-89ab-000000000001","createdAt":"2026-10-03T12:00:00.1234567+00:00"}"""
    private val bedroom =
        """{"id":"abcdef00-1234-4567-89ab-000000000003","name":"Bedroom","createdAt":"2026-10-04T12:00:00.1234567+00:00"}"""
    private val fern =
        """{"id":"abcdef00-1234-4567-89ab-000000000010","nickname":"Fern","placeId":"abcdef00-1234-4567-89ab-000000000001"}"""
    private val fig =
        """{"id":"abcdef00-1234-4567-89ab-000000000011","nickname":"Fig","placeId":"abcdef00-1234-4567-89ab-000000000002"}"""
    private val sage =
        """{"id":"abcdef00-1234-4567-89ab-000000000012","nickname":"Sage","placeId":"abcdef00-1234-4567-89ab-000000000003"}"""

    private fun store(vararg records: Pair<String, String>): MemoryRecordStore {
        val store = MemoryRecordStore()
        runBlocking {
            store.saveLocal(records.map { (kind, json) -> RawRecord.read(space, kind, json) })
        }
        return store
    }

    private fun show(store: MemoryRecordStore, actions: TodayButtonActions,
        access: RoomsAccess? = RoomsAccess(actions.owner, isCurrent = { true }, saved = {}), openPage: ((String) -> Unit)? = null,
    ) {
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalTodayButtons provides actions) {
                        RoomsScreen(CollectionView(space), openStore = { store }, language = "en", onBack = {},
                            openPage = openPage, access = access)
                    }
                }
            }
        }
    }

    private fun waitFor(text: String) {
        app.waitUntil(5_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    /** Opens the living room's page and taps the dots behind its sheet. */
    private fun openMenu(records: MemoryRecordStore, actions: TodayButtonActions,
        access: RoomsAccess? = RoomsAccess(actions.owner, isCurrent = { true }, saved = {}), openPage: ((String) -> Unit)? = null,
    ) {
        show(records, actions, access = access, openPage = openPage)
        waitFor("Living room")
        app.onNodeWithText("Living room").performClick()
        val more = app.activity.getString(R.string.rooms_more_about, "Living room")
        app.waitUntil(5_000) { app.onAllNodesWithContentDescription(more).fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithContentDescription(more).performClick()
    }

    @Test
    fun aRoomsPageSavesTheLostWateringForItsOwnPlantsOnly() {
        val actions = RecordingActions(ActiveRecords())
        openMenu(store("places" to livingRoom, "places" to shelf, "places" to bedroom,
            "plants" to fern, "plants" to fig, "plants" to sage), actions)
        waitFor("Rename")

        app.onNodeWithText("I lost track of watering here").performClick()
        waitFor("When did you stop logging?")
        // The room is already chosen, so the choice between all plants and one room is not offered.
        app.onNodeWithText("All plants").assertDoesNotExist()
        app.onNodeWithText("Since the last watering I logged").assertIsDisplayed()
        app.onNodeWithText("Save").performClick()

        assertEquals(1, actions.commands.size)
        val command = actions.commands.single() as BoardAction.Reset
        assertEquals("abcdef00-1234-4567-89ab-000000000001", command.place)
        assertEquals(LostMode.SinceLastWatering, command.mode)
        assertEquals(null, command.from)
        // The plant in the room's spot is in; the one in another room is not.
        assertEquals(
            setOf("abcdef00-1234-4567-89ab-000000000010", "abcdef00-1234-4567-89ab-000000000011"),
            command.opened.map { it.id }.toSet(),
        )
        waitFor("Watering counts from today.")
    }

    @Test
    fun cancellingReturnsToTheMenuOfTheRoom() {
        val actions = RecordingActions(ActiveRecords())
        openMenu(store("places" to livingRoom, "plants" to fern), actions)
        waitFor("Rename")

        app.onNodeWithText("I lost track of watering here").performClick()
        waitFor("When did you stop logging?")
        app.onNodeWithText("Cancel").performClick()
        waitFor("Rename")
        app.onNodeWithText("I lost track of watering here").assertIsDisplayed()
    }

    @Test
    fun aRoomWithoutPlantsDoesNotOfferTheChoice() {
        val actions = RecordingActions(ActiveRecords())
        openMenu(store("places" to livingRoom, "plants" to sage), actions)
        waitFor("Rename")

        app.onNodeWithText("I lost track of watering here").assertDoesNotExist()
    }

    @Test
    fun someoneWhoMayOnlyLookDoesNotSeeTheChoice() {
        val actions = RecordingActions(ActiveRecords())
        openMenu(store("places" to livingRoom, "plants" to fern), actions, access = null, openPage = {})
        // Without the right to edit, the sheet holds only the rows for looking.
        waitFor("Show in Plants")
        app.onNodeWithText("I lost track of watering here").assertDoesNotExist()
    }
}
