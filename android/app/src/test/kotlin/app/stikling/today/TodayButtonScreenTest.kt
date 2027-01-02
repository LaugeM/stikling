package app.stikling.today

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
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
class TodayButtonScreenTest {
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
    private fun bring(label: String) = ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
    private fun tap(label: String) { bring(label); ui.onAllNodesWithText(label).onFirst().performClick() }
    private val jar = Propagation(id(3), nickname = "Glass", medium = GrowingMedium.Water, startedOn = day(-20), waterChangeDays = 3)
    private val paper = Plant(id(1), nickname = "Paper", placeId = id(4))
    private val room = Place(id(4), "North")
    private val family = TodayData(plants = listOf(paper, paper.copy(id = id(2), nickname = "Cork", placeId = null)),
        propagations = listOf(jar), places = Places(listOf(room)), settings = UserSettings(photoReminder = true))

    @Test fun helperCanLogAndTargetTheRightPhotoAfterTheListIsRestored() {
        val a = show(family, CollectionRole.Helper)
        tap(text(R.string.td_button_today_water_changed))
        assertEquals(listOf(BoardAction.Changed(jar.id, null)), a.commands)
        tap(text(R.string.td_button_water_start))
        restart.now()
        tap(ui.activity.getString(R.string.td_button_photo_row_take_photo_of, "Glass"))
        assertEquals(listOf(SubjectType.Propagation to jar.id), a.photos)
        ui.onAllNodesWithText(text(R.string.td_button_today_row_put_off)).assertCountEquals(0)
    }

    private fun checkCompletedPlanSpacing(stacked: Boolean) {
        val plan = PestCase(id(60), pest = Pest.Thrips, startedOn = day(-30), planStartedOn = day(-30),
            planSteps = listOf(PlanStep(id(61)), PlanStep(id(62), 4)))
        val firstStep = PestTreatment(id(63), caseId = plan.id, occurredOn = day(-5), planStepId = id(61))
        val actions = show(TodayData(plants = listOf(paper), pestCases = listOf(plan),
            pestTreatments = listOf(firstStep, firstStep.copy(id = id(64), planStepId = id(62), skipped = true))))
        val watch = text(R.string.today_answer_watch)
        val treat = text(R.string.today_answer_keep_treating)
        bring(treat)
        val first = ui.onNodeWithText(watch).assertIsEnabled().getUnclippedBoundsInRoot()
        val second = ui.onNodeWithText(treat).assertIsEnabled().getUnclippedBoundsInRoot()
        // Check the button edges rather than the labels: text padding is not space between touch targets.
        if (stacked) {
            assertEquals(first.left.value, second.left.value, 1f)
            assertEquals(8f, (second.top - first.bottom).value, 1f)
        } else {
            assertEquals(first.top.value, second.top.value, 1f)
            assertEquals(8f, (second.left - first.right).value, 1f)
        }
        tap(watch)
        tap(treat)
        val choices = actions.commands.map { (it as BoardAction.Complete).item }
        assertEquals(listOf(ReminderChoice.Watch, ReminderChoice.KeepTreating), choices.map { it.choice })
        assertTrue(choices.all { it.id == plan.id })
    }

    @Test
    @Config(qualifiers = "da-rDK-w240dp-h907dp")
    fun aCompletedPlansButtonsHaveSpaceBetweenRowsOnANarrowScreen() = checkCompletedPlanSpacing(stacked = true)

    @Test
    @Config(qualifiers = "da-rDK-w600dp-h907dp")
    fun aCompletedPlansButtonsHaveSpaceOnTheSameLineOnAWideScreen() = checkCompletedPlanSpacing(stacked = false)

    @Test fun viewerCanReadThePhotoListButHasNoWriteButtons() {
        val a = show(family, CollectionRole.Viewer)
        tap(text(R.string.td_button_water_start))
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("photoRound:Plant:${paper.id}")
        ui.onAllNodesWithText(ui.activity.getString(R.string.td_button_photo_row_take_photo_of, "Paper")).assertCountEquals(0)
        ui.onAllNodesWithText(text(R.string.td_button_today_row_put_off)).assertCountEquals(0)
        assertTrue(a.commands.isEmpty())
    }

    @Test fun aRestoredFlowerChoiceBelongsToTheSameCollectionAndFlowering() {
        val editor = ActiveRecords(Login(id(9)), id(9), id(8), CollectionRole.Editor)
        val first = Actions(editor)
        val second = Actions(editor.copy(collectionId = id(7)))
        val active = mutableStateOf(first)
        val data = flowerData()
        val board = mutableStateOf(data.ready())
        restart.show { CompositionLocalProvider(LocalTodayButtons provides active.value) {
            TodayScreen(board.value, null, collection = active.value.owner.space.id)
        } }
        val list = ui.onNode(hasScrollToIndexAction())
        val skip = text(R.string.td_button_skip_flowering)
        val later = "Mint: " + text(R.string.td_button_today_row_put_off)
        fun choices() {
            list.performScrollToNode(hasContentDescription(later))
            ui.onNodeWithContentDescription(later).performClick()
            list.performScrollToNode(hasText(skip))
        }
        choices()
        restart.now()
        list.performScrollToNode(hasText(skip))
        restart.stop()
        active.value = second
        restart.start()
        list.performScrollToNode(hasContentDescription(later))
        ui.onNodeWithText(skip).assertDoesNotExist()
        choices()
        restart.stop()
        val mark = data.floweringMarks.single()
        board.value = data.copy(floweringMarks = listOf(mark.copy(id = "next", on = LooseDate(today.toString())))).ready()
        restart.start()
        list.performScrollToNode(hasContentDescription(later))
        ui.onNodeWithText(skip).assertDoesNotExist()
        choices()
        ui.onNodeWithText(skip).performClick()
        assertTrue(first.commands.isEmpty())
        assertEquals(PutOffs.pollen("p", today), (second.commands.single() as BoardAction.Delay).target.key)
    }

    @Test fun oneCareCardRowDefersThatIntervalAndPlantOnly() {
        val a = show(family.copy(settings = UserSettings(), careIntervals = listOf(CareInterval(id(6), startsOn = day(-28)))))
        val label = "Paper: " + text(R.string.td_button_today_row_put_off)
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription(label))
        ui.onNodeWithContentDescription(label).performClick()
        tap(text(R.string.td_button_today_row_week))
        assertEquals(BoardAction.Delay("care:${id(6)}:${paper.id}", Later(PutOffs.interval(id(6), paper.id, null)), 7), a.commands.single())
    }

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun welcomeBackKeepsTheRoomModeAndSelectedDateThroughRotationAndProcessRestoration() {
        val a = show(family.copy(stretches = listOf(AwayStretch(id(7), day(-10), today))))
        val start = text(R.string.td_button_lost_track_away)
        bring(start)
        val lines = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(start, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(lines)
        assertFalse(lines.single().didOverflowHeight)
        for (i in 0 until lines.single().lineCount) {
            assertFalse(lines.single().isLineEllipsized(i))
            assertTrue(lines.single().getLineRight(i) - lines.single().getLineLeft(i) <= lines.single().size.width + 1)
        }
        tap(start); tap(text(R.string.td_button_lost_track_one_room)); tap("North")
        tap(text(R.string.td_button_lost_track_from_day))
        restart.turn(); restart.now()
        tap(text(R.string.plant_page_save))
        val cmd = a.commands.single() as BoardAction.Reset
        assertEquals(room.id, cmd.place)
        assertEquals(LostMode.FromDay, cmd.mode)
        assertEquals(day(-30), cmd.from)
        assertEquals(listOf(paper.id), cmd.opened.map { it.id })
    }
}
