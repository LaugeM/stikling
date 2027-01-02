package app.stikling.today

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.SyncStatus
import app.stikling.account.Login
import app.stikling.core.care.AwayStretch
import app.stikling.core.care.SubjectType
import app.stikling.core.model.Attention
import app.stikling.core.model.LightLevel
import app.stikling.core.model.Place
import app.stikling.core.model.Plant
import app.stikling.core.model.Problem
import app.stikling.core.model.UserSettings
import app.stikling.core.rooms.RoomMoveReceipt
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.BoardAction
import app.stikling.core.today.Places
import app.stikling.core.today.TodayButtonTargets
import app.stikling.core.today.TodayData
import app.stikling.core.today.UpdateTrend
import app.stikling.rooms.PlaceEntry
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.testStatus
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The plants to bring in, the season put-offs and how a problem looks, on the Today tab itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodaySeasonScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private class Moves(override val owner: ActiveRecords) : TodayMoveActions {
        var value by mutableStateOf(SeasonMoveState())
        override val state: SeasonMoveState get() = value
        val moved = mutableListOf<List<BringInPlant>>()
        val trends = mutableListOf<Pair<String, UpdateTrend>>()
        var inspected: Boolean? = null
        var dropped = 0
        var picks = mutableListOf<PlaceEntry>()
        override fun pick(entry: PlaceEntry) { picks += entry; value = value.copy(entry = entry) }
        override fun dismiss() {}
        override fun move(plants: List<BringInPlant>) { moved += plants }
        override fun undoMove() {}
        override fun inspect(quarantine: Boolean) { inspected = quarantine }
        override fun dropCameIn() { dropped++ }
        override fun trend(problemId: String, due: LocalDate, trend: UpdateTrend) { trends += problemId to trend }
    }

    private class Buttons(override val owner: ActiveRecords) : TodayButtonActions {
        override val busy = false
        override val notice: BoardNotice? = null
        val commands = mutableListOf<BoardAction>()
        val names = mutableListOf<String>()
        override fun dismiss() {}
        override fun camera(type: SubjectType, id: String, name: String) {}
        override fun perform(day: LocalDate, action: BoardAction, name: String, next: String?, place: WaterPlace?, finished: (Boolean) -> Unit) {
            commands += action
            names += name
            finished(true)
        }
    }

    private class Away(override val canEdit: Boolean) : TodayAwayActions {
        var changes = 0
        override val state = TodayAwayState()
        override fun imBack() {}
        override fun change(stretchId: String?) { changes++ }
    }

    private fun text(id: Int, vararg args: Any) = ui.activity.getString(id, *args)

    private val patio = Place(id(4), name = "Patio", outdoors = true)
    private val kitchen = Place(id(5), name = "Kitchen")

    private fun data() = TodayData(
        plants = listOf(
            Plant(id(1), nickname = "Lemon", placeId = patio.id, lowestTemperature = 2.5),
            Plant(id(2), nickname = "Olive", placeId = patio.id),
        ),
        problems = listOf(Problem("p", id(2), startedOn = day(-12), lookAgainOn = day(-5), signs = listOf("YellowLeaves"))),
        places = Places(listOf(patio, kitchen)),
        settings = UserSettings(firstFrost = "12-20"),
    )

    private fun editor(role: CollectionRole = CollectionRole.Editor) =
        ActiveRecords(Login(id(9)), id(9), id(8), role)

    private fun show(moves: Moves, role: CollectionRole = CollectionRole.Editor, buttons: Buttons = Buttons(editor(role))) {
        val active = editor(role)
        val board = data().ready(role)
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalTodayMoves provides moves, LocalTodayButtons provides buttons) {
                        TodayScreen(board, null, canEdit = active.canEdit, collection = active.space.id)
                    }
                }
            }
        }
    }

    private fun list() = ui.onNode(hasScrollToIndexAction())

    @Test fun anEditorPicksAnIndoorRoomThenMovesOnePlantAndTheWholeListIn() {
        val moves = Moves(editor())
        show(moves)
        list().performScrollToNode(hasText("Kitchen"))
        ui.onAllNodesWithText("Kitchen").onFirst().performClick()
        assertEquals(listOf(PlaceEntry("Kitchen")), moves.picks)

        val moved = "Lemon: " + text(R.string.today_moved_in)
        list().performScrollToNode(hasContentDescription(moved))
        ui.onNodeWithContentDescription(moved).assertHeightIsAtLeast(48.dp).performClick()
        // The move starts from the place the row showed
        assertEquals(listOf(listOf(BringInPlant(id(1), patio.id))), moves.moved)

        list().performScrollToNode(hasText(text(R.string.today_move_all_in)))
        ui.onNodeWithText(text(R.string.today_move_all_in)).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf(BringInPlant(id(1), patio.id), BringInPlant(id(2), patio.id)), moves.moved.last())
    }

    @Test fun theListSaysWhatHappenedAndOffersTheCameInChoices() {
        val moves = Moves(editor())
        show(moves)
        ui.runOnIdle { moves.value = SeasonMoveState(message = text(R.string.today_bring_in_pick)) }
        list().performScrollToNode(hasText(text(R.string.today_bring_in_pick)))
        ui.onNodeWithText(text(R.string.today_bring_in_pick)).assertIsDisplayed()

        ui.runOnIdle { moves.value = SeasonMoveState(cameIn = listOf(id(1), id(2))) }
        list().performScrollToNode(hasText(text(R.string.today_list_came_in, "2 plants")))
        ui.onNodeWithText(text(R.string.today_list_came_in, "2 plants")).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.list_quarantine)).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(true, moves.inspected)
        ui.onNodeWithText(text(R.string.map_seen_no_signs)).performClick()
        assertEquals(false, moves.inspected)
        ui.onNodeWithText(text(R.string.map_not_now)).performClick()
        assertEquals(1, moves.dropped)
    }

    @Test fun notThisYearAndNotThisWinterPutOffTheWholeListForTheSeason() {
        val moves = Moves(editor())
        val buttons = Buttons(editor())
        val winterData = data().copy(
            plants = data().plants + Plant(id(3), nickname = "Fern", placeId = kitchen.id, likesLight = LightLevel.DirectSun),
        )
        val board = winterData.ready()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalTodayMoves provides moves, LocalTodayButtons provides buttons) {
                        TodayScreen(board, null, canEdit = true, collection = editor().space.id)
                    }
                }
            }
        }
        // The bring-in list answers for every plant in it, and the winter note for the season
        list().performScrollToNode(hasText(text(R.string.td_button_today_not_this_year)))
        ui.onNodeWithText(text(R.string.td_button_today_not_this_year)).performClick()
        val bring = buttons.commands.single() as BoardAction.Delay
        assertEquals("bringIn:${TodayButtonTargets.SeasonRow}", bring.row)
        assertEquals("bring-in:2026", bring.target.key)
        assertEquals(LocalDate.parse("2027-01-04"), bring.target.skip?.until)
        assertNull(bring.days)
        assertEquals(text(R.string.today_bring_in), buttons.names.single())

        list().performScrollToNode(hasText(text(R.string.today_not_this_winter)))
        ui.onNodeWithText(text(R.string.today_not_this_winter)).assertHeightIsAtLeast(48.dp).performClick()
        val winter = buttons.commands.last() as BoardAction.Delay
        assertEquals("winterLight:${TodayButtonTargets.SeasonRow}", winter.row)
        assertEquals("winter-light:2026", winter.target.key)
        assertEquals(text(R.string.today_winter_light_name), buttons.names.last())
        assertEquals(LocalDate.parse("2027-03-01"), winter.target.skip?.until)
    }

    @Test fun anEditorRatesAProblemOnItsLookAgainRow() {
        val moves = Moves(editor())
        show(moves)
        val better = text(R.string.problems_trend_better)
        list().performScrollToNode(hasText(better))
        ui.onNodeWithText(better).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf("p" to UpdateTrend.Better), moves.trends)
        ui.onNodeWithText(text(R.string.today_trend_same)).performClick()
        assertEquals("p" to UpdateTrend.Same, moves.trends.last())
        ui.onNodeWithText(text(R.string.problems_trend_worse)).performClick()
        assertEquals("p" to UpdateTrend.Worse, moves.trends.last())
    }

    @Test fun aHelperAndAViewerGetNoBringInOrTrendButtons() {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val moves = Moves(editor(role))
            show(moves, role)
            list().performScrollToKey("bringIn:${id(1)}")
            ui.onAllNodesWithText(text(R.string.today_move_all_in)).assertCountEquals(0)
            ui.onAllNodesWithText(text(R.string.td_button_today_not_this_year)).assertCountEquals(0)
            ui.onAllNodesWithText(text(R.string.today_moved_in)).assertCountEquals(0)
            list().performScrollToKey("lookAgain:p")
            ui.onAllNodesWithText(text(R.string.problems_trend_better)).assertCountEquals(0)
            ui.onAllNodesWithText(text(R.string.today_trend_same)).assertCountEquals(0)
            assertTrue(moves.moved.isEmpty() && moves.trends.isEmpty())
        }
    }

    @Test fun anEmptyTodayOffersAWayToAwayForAnEditorButNotForAHelperOrAViewer() {
        fun showFirstRun(canEdit: Boolean, away: TodayAwayActions?) {
            ui.activityRule.scenario.onActivity {
                it.setContent {
                    StiklingTheme {
                        TodayScreen(TodayUi.FirstRun("Thursday 17 December"), null, canEdit = canEdit,
                            awayActions = away, onAddPlant = {})
                    }
                }
            }
        }
        val actions = Away(canEdit = true)
        showFirstRun(canEdit = true, actions)
        ui.onNodeWithText(text(R.string.away_title)).assertHeightIsAtLeast(48.dp).assertIsDisplayed().performClick()
        assertEquals(1, actions.changes)

        showFirstRun(canEdit = false, Away(canEdit = false))
        ui.onAllNodesWithText(text(R.string.away_title)).assertCountEquals(0)
    }

    @Test fun aFirstRunWithAnAbsenceRunningHasNoEntry() {
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    TodayScreen(TodayUi.FirstRun("Thursday 17 December", away = true), null, canEdit = true,
                        awayActions = Away(canEdit = true), onAddPlant = {})
                }
            }
        }
        ui.onAllNodesWithText(text(R.string.away_title)).assertCountEquals(0)
    }

    @Test fun thePickerLeavesOutExposedSpotsInAnIndoorRoom() {
        val window = Place(id(6), name = "Window", roomId = kitchen.id)
        val ledge = Place(id(7), name = "Outside", roomId = kitchen.id, outdoors = true)
        val board = data().copy(places = Places(listOf(patio, kitchen, window, ledge))).ready()
        assertEquals(listOf(window.id), board.buttons!!.bringInRooms.single().spots.map { it.id })
    }

    @Test fun withOnlyOutdoorRoomsTheRoomPickerStillStandsSoANewOneCanBeTyped() {
        val moves = Moves(editor())
        // Only the patio, which is outdoors: it is not a room to bring plants into
        val outdoors = TodayData(
            plants = listOf(Plant(id(1), nickname = "Lemon", placeId = patio.id)),
            places = Places(listOf(patio)),
            settings = UserSettings(firstFrost = "12-20"),
        )
        val board = outdoors.ready()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalTodayMoves provides moves, LocalTodayButtons provides Buttons(editor())) {
                        TodayScreen(board, null, canEdit = true, collection = editor().space.id)
                    }
                }
            }
        }
        assertTrue(board.buttons!!.bringInRooms.isEmpty())
        list().performScrollToNode(hasText(text(R.string.act_potup_new_room)))
        ui.onNodeWithText(text(R.string.act_potup_new_room)).assertIsDisplayed().performClick()
        list().performScrollToNode(hasText(text(R.string.act_potup_new_room_label)))
        ui.onNodeWithText(text(R.string.act_potup_new_room_label)).assertIsDisplayed()
    }

    @Test fun theBringInSectionStaysWhileAMoveCanBeUndoneAndTheListIsGone() {
        val moves = Moves(editor())
        // The last plant has been moved in, so the refresh has taken its row off the board
        val board = TodayData(plants = listOf(Plant(id(3), nickname = "Fern", placeId = kitchen.id)))
            .ready()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalTodayMoves provides moves, LocalTodayButtons provides Buttons(editor())) {
                        TodayScreen(board, null, canEdit = true, collection = editor().space.id)
                    }
                }
            }
        }
        ui.onAllNodesWithText(text(R.string.map_undo)).assertCountEquals(0)

        // The move is saved and waits to be undone, with plants still waiting for the quarantine answer
        ui.runOnIdle {
            moves.value = SeasonMoveState(
                message = "Moved 2 plants to Kitchen.", cameIn = listOf(id(1), id(2)),
                entry = PlaceEntry("Kitchen"), receipts = listOf(roomMove(id(1)), roomMove(id(2))),
            )
        }
        list().performScrollToNode(hasText(text(R.string.map_undo)))
        ui.onNodeWithText(text(R.string.map_undo)).assertHeightIsAtLeast(48.dp).assertIsDisplayed()
        list().performScrollToNode(hasText(text(R.string.list_quarantine)))
        ui.onNodeWithText(text(R.string.list_quarantine)).assertIsDisplayed()
    }

    @Test fun aRefusedMoveShowsItsReasonBesideWhatUndoTakesBack() {
        val moves = Moves(editor())
        // The previous batch still has its Undo, and a refused move after it has its own reason
        val summary = "Moved 1 plant to Kitchen."
        moves.value = SeasonMoveState(
            message = text(R.string.today_bring_in_frost), error = true,
            undoMessage = summary, receipts = listOf(roomMove(id(1))),
            entry = PlaceEntry("Kitchen"), cameIn = listOf(id(1)),
        )
        show(moves)
        // The section stays, since the previous move can still be undone
        list().performScrollToNode(hasText(text(R.string.map_undo)))
        ui.onNodeWithText(text(R.string.map_undo)).assertExists().assertHeightIsAtLeast(48.dp)
        // The refusal and the line saying what Undo takes back are both shown
        ui.onNodeWithText(text(R.string.today_bring_in_frost)).assertExists()
        ui.onNodeWithText(summary).assertExists()
    }

    private fun roomMove(plant: String) = RoomMoveReceipt(
        plant, cutting = false, from = patio.id, to = kitchen.id, entry = id(60), cameIn = true,
    )

    private fun withCollection(test: (StiklingApplication, ActiveRecords) -> Unit) {
        val app = ui.activity.application as StiklingApplication
        val first = editor()
        val status = app.testStatus()
        val before = status.value
        try {
            runBlocking {
                fun record(kind: String, json: String) = TodayRecords.record(kind, json, first.space)
                app.records.open().saveLocal(listOf(
                    record("places", """{"id":"${patio.id}","name":"Patio","outdoors":true}"""),
                    record("places", """{"id":"${kitchen.id}","name":"Kitchen"}"""),
                    record("plants", """{"id":"${id(1)}","nickname":"Lemon","placeId":"${patio.id}"}"""),
                    record("plants", """{"id":"${id(2)}","nickname":"Olive","placeId":"${patio.id}"}"""),
                    record("problems", """{"id":"${id(80)}","subjectId":"${id(1)}","startedOn":"${day(-12)}","lookAgainOn":"${day(-2)}","signs":["YellowLeaves"]}"""),
                ))
            }
            ui.runOnIdle { status.value = SyncStatus(signedIn = true, localLoaded = true, active = first) }
            test(app, first)
        } finally {
            ui.runOnIdle { status.value = before }
        }
    }

    private fun write(model: TodayMoveActions, action: TodayMoveActions.() -> Unit) {
        ui.runOnIdle { model.action() }
        ui.waitUntil(10_000) { ui.runOnIdle { !model.state.busy } }
    }

    @Test fun aRescheduledLookAgainDoesNotSayTheProblemIsGone() = withCollection { app, first ->
        val model = TodayMoveActionsModel(app, first)
        write(model) { trend(id(80), day(-5), UpdateTrend.Better) }
        assertEquals(text(R.string.today_look_again_changed), model.state.message)
    }

    @Test fun undoOnlyTakesBackTheLatestBatchAndKeepsEarlierPlantsWaiting() = withCollection { app, first ->
        val model = TodayMoveActionsModel(app, first)
        val lemon = BringInPlant(id(1), patio.id)
        val olive = BringInPlant(id(2), patio.id)
        write(model) { pick(PlaceEntry("Kitchen")); move(listOf(lemon)) }
        // The list still shows Lemon on the patio. Only Olive moves on this tap.
        write(model) { move(listOf(lemon, olive)) }
        assertEquals(listOf(olive.id), model.state.receipts.map { it.id })
        assertEquals(listOf(lemon.id, olive.id), model.state.cameIn)
        write(model) { undoMove() }
        assertEquals(listOf(lemon.id), model.state.cameIn)
        assertTrue(model.state.receipts.isEmpty())
        assertEquals(text(R.string.today_list_moved_back, "1 plant"), model.state.message)
    }

    @Test fun aSecondTapBeforeReloadKeepsTheWholeMoveAndItsMessage() = withCollection { app, first ->
        val model = TodayMoveActionsModel(app, first)
        val rows = listOf(BringInPlant(id(1), patio.id), BringInPlant(id(2), patio.id))
        write(model) { pick(PlaceEntry("Kitchen")); move(rows) }
        val saved = model.state
        assertEquals(2, saved.receipts.size)
        write(model) { move(rows.take(1)) }
        assertEquals(saved, model.state)
        write(model) { move(rows) }
        assertEquals(saved, model.state)
        ui.runOnIdle { model.dropCameIn() }
        assertEquals(saved.message, model.state.message)
        write(model) { undoMove() }
        assertEquals(text(R.string.today_list_moved_back, "2 plants"), model.state.message)
    }

    @Test fun aRepeatWithASkippedPlantAndATrendKeepsTheOriginalUndoSummary() = withCollection { app, first ->
        val model = TodayMoveActionsModel(app, first)
        val rows = listOf(BringInPlant(id(1), patio.id), BringInPlant(id(2), patio.id))
        val other = TodayMoveActionsModel(app, first)
        write(other) { pick(PlaceEntry("Hall")); move(rows.take(1)) }
        write(model) { pick(PlaceEntry("Kitchen")); move(rows) }
        val saved = model.state
        assertEquals(listOf(id(2)), saved.receipts.map { it.id })
        write(model) { move(rows) }
        assertEquals(saved.receipts, model.state.receipts)
        assertEquals(text(R.string.today_list_moved, "1 plant", "Kitchen"), model.state.undoMessage)
        write(model) { trend(id(80), day(-5), UpdateTrend.Better) }
        assertEquals(text(R.string.today_list_moved, "1 plant", "Kitchen"), model.state.undoMessage)
        write(model) { undoMove() }
        assertEquals(text(R.string.today_list_moved_back, "1 plant"), model.state.message)
    }

    @Test fun aRefusedDestinationKeepsTheUndoOfThePreviousMove() = withCollection { app, first ->
        val model = TodayMoveActionsModel(app, first)
        write(model) { pick(PlaceEntry("Kitchen")); move(listOf(BringInPlant(id(1), patio.id))) }
        assertEquals(1, model.state.receipts.size)
        val summary = text(R.string.today_list_moved, "1 plant", "Kitchen")
        write(model) { pick(PlaceEntry("Patio")); move(listOf(BringInPlant(id(2), patio.id))) }
        // The refusal took nothing back, so Undo and the line saying what it takes back both stay
        assertEquals(text(R.string.today_bring_in_frost), model.state.message)
        assertTrue(model.state.error)
        assertEquals(summary, model.state.undoMessage)
        assertEquals(listOf(id(1)), model.state.receipts.map { it.id })
        assertEquals(listOf(id(1)), model.state.cameIn)
        write(model) { undoMove() }
        assertTrue(model.state.receipts.isEmpty())
        assertEquals(text(R.string.today_list_moved_back, "1 plant"), model.state.message)
    }

    @Test fun aPlantAnotherDeviceMovedIntoThePickedRoomSaysSoAndKeepsTheLastUndo() = withCollection { app, first ->
        val model = TodayMoveActionsModel(app, first)
        write(model) { pick(PlaceEntry("Kitchen")); move(listOf(BringInPlant(id(1), patio.id))) }
        val saved = model.state
        // Another device moved Olive into the Kitchen while Today still showed it on the Patio
        val other = TodayMoveActionsModel(app, first)
        write(other) { pick(PlaceEntry("Kitchen")); move(listOf(BringInPlant(id(2), patio.id))) }
        assertEquals(1, other.state.receipts.size)

        write(model) { move(listOf(BringInPlant(id(2), patio.id))) }
        // Olive is somewhere else than its row said, even though that is the room picked
        assertEquals(ui.activity.resources.getQuantityString(R.plurals.today_list_elsewhere, 1, 1), model.state.message)
        assertEquals(saved.receipts, model.state.receipts)
        assertEquals(saved.undoMessage, model.state.undoMessage)
        assertFalse(model.state.error)
    }

    @Test fun aNewerMoveIsLeftAloneAndUndoExplainsWhy() = withCollection { app, first ->
        val model = TodayMoveActionsModel(app, first)
        write(model) { pick(PlaceEntry("Kitchen")); move(listOf(BringInPlant(id(1), patio.id))) }
        val other = TodayMoveActionsModel(app, first)
        write(other) { pick(PlaceEntry("Hall")); move(listOf(BringInPlant(id(1), kitchen.id))) }
        assertEquals(1, other.state.receipts.size)
        write(model) { undoMove() }
        assertTrue(model.state.error)
        assertEquals(text(R.string.today_undo_changed), model.state.message)
    }

    @Test fun theMovesOfOneCollectionStandThroughATurnAndNeverShowInAnother() = withCollection { app, first ->
        val second = first.copy(collectionId = id(7))
        var active by mutableStateOf(first)
        var shown: TodayMoveActions? = null
        var made = 0
        val board = data().ready()
        val restart = Restart(ui)
        restart.show {
            val moves = rememberTodayMoves(app, active) {}
            shown = moves
            made++
            CompositionLocalProvider(LocalTodayMoves provides moves, LocalTodayButtons provides Buttons(active)) {
                TodayScreen(board, null, canEdit = true, collection = active.space.id)
            }
        }
        ui.waitForIdle()
        val firstModel = requireNotNull(shown)
        assertNull(firstModel.state.entry.place)
        ui.runOnIdle { firstModel.pick(PlaceEntry("Kitchen")) }
        write(firstModel) { move(listOf(BringInPlant(id(1), patio.id))) }
        val receipt = firstModel.state.receipts.single()
        assertEquals(kitchen.id, receipt.to)
        assertNotNull(receipt.entry)

        // The phone is turned: the screen is made again, so the moves have to wait in the model
        val before = made
        restart.turn()
        // Waiting for idle lets the change reach the screen. A wait that only reads a variable doesn't.
        ui.waitForIdle()
        assertTrue(made > before)
        assertSame(firstModel, shown)
        assertEquals(receipt, shown!!.state.receipts.single())
        assertEquals(PlaceEntry("Kitchen"), shown!!.state.entry)

        // The other collection gets a model of its own, with nothing of the first one's choices
        ui.runOnIdle {
            active = second
            app.testStatus().value = app.testStatus().value.copy(active = second)
        }
        ui.waitForIdle()
        val secondModel = requireNotNull(shown)
        assertNotSame(firstModel, secondModel)
        assertNull(secondModel.state.entry.place)
        assertTrue(secondModel.state.receipts.isEmpty())

        // Coming back to the first collection, its own choice and its Undo are still there
        ui.runOnIdle {
            active = first
            app.testStatus().value = app.testStatus().value.copy(active = first)
        }
        ui.waitForIdle()
        assertSame(firstModel, shown)
        assertEquals(receipt, shown!!.state.receipts.single())
        assertEquals(PlaceEntry("Kitchen"), shown!!.state.entry)
        write(firstModel) { undoMove() }
        assertTrue(firstModel.state.receipts.isEmpty())
        assertEquals(text(R.string.today_list_moved_back, "1 plant"), firstModel.state.message)
    }

    @Test fun theDayBackKeepsUndoWhenTheLastPlantIsMovedIn() {
        val moves = Moves(editor())
        moves.value = SeasonMoveState(message = "Moved 1 plant to Kitchen.", cameIn = listOf(id(1)), receipts = listOf(roomMove(id(1))))
        val board = TodayData(
            // The panel of the day back needs a plant to look at
            plants = listOf(
                Plant(id(1), nickname = "Lemon", placeId = kitchen.id, attention = Attention("Brown tips", day(-5))),
            ),
            places = Places(listOf(patio, kitchen)),
            stretches = listOf(AwayStretch("trip", day(-7), day(0))),
        ).ready()
        assertNotNull(board.back)
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalTodayMoves provides moves, LocalTodayButtons provides Buttons(editor())) {
                        TodayScreen(board, null, canEdit = true, collection = editor().space.id)
                    }
                }
            }
        }
        list().performScrollToNode(hasText(text(R.string.map_undo)))
        ui.onNodeWithText(text(R.string.map_undo)).assertIsDisplayed()
        list().performScrollToNode(hasText(text(R.string.list_quarantine)))
        ui.onNodeWithText(text(R.string.list_quarantine)).assertIsDisplayed()
    }

    @Test fun anotherCollectionOpenedDuringAMoveOrAnAnswerLeavesTheFirstReadyAgain() {
        val app = ui.activity.application as StiklingApplication
        val first = editor()
        val second = first.copy(collectionId = id(7))
        val active = MutableStateFlow(first)
        val store = MemoryRecordStore()
        val problem = id(80)
        fun record(kind: String, json: String) = TodayRecords.record(kind, json, first.space)
        val originals = listOf(
            record("places", """{"id":"${patio.id}","name":"Patio","outdoors":true}"""),
            record("places", """{"id":"${kitchen.id}","name":"Kitchen"}"""),
            record("plants", """{"id":"${id(1)}","nickname":"Lemon","placeId":"${patio.id}"}"""),
            record("problems", """{"id":"$problem","subjectId":"${id(1)}","startedOn":"${day(-12)}","lookAgainOn":"${day(0)}","signs":["YellowLeaves"]}"""),
        )
        runBlocking { store.saveLocal(originals) }
        // Switching must happen while the operation is still outstanding, not after a quick read returned.
        val allowRead = Channel<Unit>(capacity = 1)
        var reloads = 0
        val model = TodayMoveActionsModel(app, first, current = { active.value }, openStore = {
            allowRead.receive()
            store
        }).also { it.reload = { reloads++ } }
        try {
            val writes = listOf<() -> Unit>(
                { model.pick(PlaceEntry("Kitchen")); model.move(listOf(BringInPlant(id(1), patio.id))) },
                { model.trend(problem, day(0), UpdateTrend.Better) },
            )
            for (write in writes) {
                ui.runOnUiThread {
                    active.value = first
                    write()
                    assertTrue(model.state.busy)
                    active.value = second
                    check(allowRead.trySend(Unit).isSuccess)
                }
                ui.waitUntil(10_000) { ui.runOnIdle { !model.state.busy } }
                assertEquals(PlaceEntry("Kitchen"), model.state.entry)
            }
            assertEquals(0, reloads)
            assertEquals(originals, runBlocking { originals.map { store.find(it.key) } })
        } finally {
            allowRead.cancel()
        }
    }
}
