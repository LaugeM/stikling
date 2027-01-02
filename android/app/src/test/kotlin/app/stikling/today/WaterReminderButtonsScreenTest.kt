package app.stikling.today

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.MutableState
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.account.Login
import app.stikling.core.care.*
import app.stikling.core.model.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.today
import kotlinx.datetime.LocalDate
import kotlin.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Use the Today tab itself, not just its individual controls. The camera test ends at the OS hand-off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WaterReminderButtonsScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val restart by lazy { Restart(ui) }
    private fun text(id: Int) = ui.activity.getString(id)

    private class Actions(override val owner: ActiveRecords) : TodayButtonActions {
        override val busy = false
        override val notice: BoardNotice? = null
        val commands = mutableListOf<BoardAction>()
        val photos = mutableListOf<Pair<SubjectType, String>>()
        override fun dismiss() {}
        override fun camera(type: SubjectType, id: String, name: String) { photos += type to id }
        override fun perform(day: LocalDate, action: BoardAction, name: String, next: String?, place: WaterPlace?, finished: (Boolean) -> Unit) {
            commands += action
            finished(true)
        }
    }
    private fun show(data: TodayData, role: CollectionRole? = null): Actions {
        val active = if (role == null) ActiveRecords() else ActiveRecords(Login(id(9)), id(9), id(8), role)
        val actions = Actions(active)
        val board = data.ready(role ?: CollectionRole.Editor)
        restart.show { CompositionLocalProvider(LocalTodayButtons provides actions) {
            TodayScreen(board, null, canEdit = active.canEdit, collection = active.space.id)
        } }
        return actions
    }
    private val plant = Plant(id(1), nickname = "Fern")
    private val data = TodayData(plants = listOf(plant), settings = UserSettings(wateringReminder = true),
        careLogs = (1..9).map { CareLog(id(70 + it), plant.id, day(-7 * it), CareKind.Watered) })
    private fun tapRow(label: String) {
        val wanted = hasContentDescription("Fern: $label")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(wanted)
        ui.onNode(wanted).performClick()
    }
    @Test fun editorCanPickAReadingAndNoMeterWithoutLoggingWater() {
        val editor = show(data)
        tapRow(text(R.string.today_answer_wet)); tapRow("6")
        tapRow(text(R.string.today_answer_wet)); tapRow(text(R.string.today_answer_no_meter))
        val choices = editor.commands.map { it as BoardAction.AnswerWater }
        assertEquals(listOf(6, null),choices.map { it.reading })
        assertTrue(choices.all { !it.watered && it.offer.plant == plant.id })
    }
    @Test fun helperCanWaterButCannotPostponeOrEnterAReading() {
        val helper = show(data, CollectionRole.Helper)
        tapRow(text(R.string.today_answer_watered))
        assertTrue((helper.commands.single() as BoardAction.AnswerWater).watered)
        for (res in listOf(R.string.today_answer_wet,R.string.td_button_today_row_put_off))
            ui.onNodeWithContentDescription("Fern: " + text(res)).assertDoesNotExist()
    }
    private fun fourDayData(count: Int): TodayData {
        val plants = if (count == 1) listOf(plant) else listOf(plant, Plant(id(2), nickname = "Zulu"))
        return data.copy(plants = plants, careLogs = plants.flatMapIndexed { index, p ->
            (1..9).map { CareLog(id(100 + index * 10 + it), p.id, day(-4 * it), CareKind.Watered) }
        })
    }

    private val laterStamp = Instant.parse("2026-12-17T13:00:00Z")
    private val earlierStamp = Instant.parse("2026-12-17T12:00:00Z")
    private fun putOffFor(key: String, stamp: Instant) =
        PutOffs(listOf(PutOff(PutOffs.id(key), key, day(1), updatedAt = stamp)), today)

    @Test fun restoredWaterRepliesKeepExactlyOneUndoForTheNewerAnswer() {
        val active = ActiveRecords()
        val before = fourDayData(2)
        val offer = before.ready().buttons!!.targets.water.getValue(plant.id)
        assertEquals(4, offer.guess.usualDays)
        val key = PutOffs.water(plant.id, offer.guess.lastWatered)
        val delay = WaterReply(today, key, day(1), false, 0, delayStamp = earlierStamp.toString())
        val wet = WaterTicket(today, plant.id, false, offer.guess.form, emptyMap(), key, laterStamp.toString(), day(1))
        val answer = WaterReply(today, "answer:" + plant.id, today, false, 0, ticket = wet)
        val board = mutableStateOf(before.copy(putOffs = putOffFor(key, earlierStamp)).ready())
        // Seed the real saved-state cache, including marks from the old version, and restore it on rotation.
        lateinit var supplied: MutableState<List<WaterReply>>
        var seeded = false
        restart.show {
            val cached = rememberWaterReplies(active)
            SideEffect {
                supplied = cached
                if (!seeded) {
                    seeded = true
                    cached.value = listOf(delay)
                }
            }
            val actions = remember { object : TodayButtonActions {
                override val owner = active
                override val busy = false
                override val notice: BoardNotice? = null
                override val waterReplies get() = cached.value
                override fun dismiss() {}
                override fun perform(day: LocalDate, action: BoardAction, name: String, next: String?, place: WaterPlace?, finished: (Boolean) -> Unit) =
                    error("No write expected")
                override fun camera(type: SubjectType, id: String, name: String) = error("No camera")
            } }
            CompositionLocalProvider(LocalTodayButtons provides actions) { TodayScreen(board.value, null, canEdit = true, collection = active.space.id) }
        }
        val undo = hasContentDescription("Fern: " + text(R.string.td_button_undo))
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(undo)
        ui.onAllNodes(undo).assertCountEquals(1)
        // B lifts A's delay, then A answers wet. The new delay has exactly the same due date.
        ui.runOnIdle { board.value = before.ready() }
        ui.onAllNodes(undo).assertCountEquals(0)
        val after = before.copy(putOffs = putOffFor(key, laterStamp)).ready()
        ui.runOnIdle { supplied.value = listOf(delay, answer); board.value = after }
        assertEquals(listOf(answer), replaceWaterReply(listOf(delay), answer))
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(undo)
        ui.onAllNodes(undo).assertCountEquals(1)
        restart.turn()
        ui.runOnIdle { assertEquals(listOf(answer), supplied.value) }
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(undo)
        ui.onAllNodes(undo).assertCountEquals(1)
        // Without the newest local reply, A's old delay must not adopt a newer same-expiry revision.
        ui.runOnIdle { supplied.value = listOf(delay) }
        ui.onAllNodes(undo).assertCountEquals(0)
    }

    private fun keyboardAnswerAndUndo(count: Int) {
        val active = ActiveRecords()
        val before = fourDayData(count)
        val board = mutableStateOf(before.ready())
        val commands = mutableListOf<BoardAction>()
        // Material buttons take keyboard focus in keyboard mode. A Robolectric activity starts in touch mode,
        // even before our first Enter, so use the same keyboard environment as RoundScreenTest.
        val keys = object : InputModeManager {
            override val inputMode = InputMode.Keyboard
            override fun requestInputMode(inputMode: InputMode) = inputMode == InputMode.Keyboard
        }
        restart.show {
            val saved = rememberWaterReplies(active)
            val actions = remember { object : TodayButtonActions {
                override val owner = active
                override val busy = false
                override var notice by mutableStateOf<BoardNotice?>(null)
                override val waterReplies get() = saved.value
                override fun dismiss() { notice = null }
                override fun focused(message: BoardNotice) { if (notice === message) notice = message.copy(moveFocus = false) }
                override fun camera(type: SubjectType, id: String, name: String) = error("No camera")
                override fun perform(day: LocalDate, action: BoardAction, name: String, next: String?, place: WaterPlace?, finished: (Boolean) -> Unit) {
                    commands += action
                    when (action) {
                        is BoardAction.AnswerWater -> {
                            assertFalse(action.watered)
                            assertNull(action.reading)
                            val key = PutOffs.water(action.offer.plant, action.offer.guess.lastWatered)
                            val ticket = WaterTicket(day, action.offer.plant, false, action.offer.guess.form,
                                emptyMap(), key, laterStamp.toString(), TodayRecords.day(1))
                            val position = checkNotNull(place)
                            saved.value = replaceWaterReply(saved.value, WaterReply(day, "answer:" + ticket.plant,
                                day, position.coming, position.index, ticket))
                            board.value = before.copy(putOffs = putOffFor(key, laterStamp)).ready()
                        }
                        is BoardAction.UndoAnswer -> {
                            saved.value = saved.value.filter { it.plant != action.ticket.plant }
                            board.value = before.ready()
                        }
                        else -> error("Unexpected action $action")
                    }
                    notice = BoardNotice("Saved", day, focus = next)
                    finished(true)
                }
            } }
            CompositionLocalProvider(LocalInputModeManager provides keys, LocalTodayButtons provides actions) {
                TodayScreen(board.value, null, canEdit = true, collection = active.space.id)
            }
        }
        fun keyPress(label: Int, takeFocus: Boolean) {
            val wanted = hasContentDescription("Fern: " + text(label))
            if (takeFocus) {
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(wanted)
                ui.onNode(wanted).performSemanticsAction(SemanticsActions.RequestFocus)
            }
            ui.onNode(wanted).assertIsFocused().performKeyInput { keyDown(Key.Enter); keyUp(Key.Enter) }
        }
        keyPress(R.string.today_answer_wet, true)
        keyPress(R.string.today_answer_no_meter, true)
        val undo = hasContentDescription("Fern: " + text(R.string.td_button_undo))
        ui.waitUntil(5_000) { ui.onAllNodes(undo and isFocused()).fetchSemanticsNodes().size == 1 }
        keyPress(R.string.td_button_undo, false)
        val firstAnswer = hasContentDescription("Fern: " + text(R.string.today_answer_watered))
        ui.waitUntil(5_000) { ui.onAllNodes(firstAnswer and isFocused()).fetchSemanticsNodes().size == 1 }
        assertEquals(2, commands.size)
        assertEquals(plant.id, (commands[0] as BoardAction.AnswerWater).offer.plant)
        assertEquals(plant.id, (commands[1] as BoardAction.UndoAnswer).ticket.plant)
    }

    @Test
    @Config(qualifiers = "en-rGB-w412dp-h907dp-keysexposed-qwerty")
    fun keyboardRestoresFocusToTheSamePlantWithTwoWateringRows() = keyboardAnswerAndUndo(2)
    @Test
    @Config(qualifiers = "en-rGB-w412dp-h907dp-keysexposed-qwerty")
    fun keyboardRestoresFocusToTheSamePlantWithOnlyOneWateringRow() = keyboardAnswerAndUndo(1)

}
