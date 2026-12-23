package app.stikling.today

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.care.AwayKind
import app.stikling.core.care.AwayStretch
import app.stikling.core.model.Plant
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayData
import app.stikling.today.TodayRecords.day
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodayAwayScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private class Actions(
        override val canEdit: Boolean,
        initial: TodayAwayState = TodayAwayState(),
    ) : TodayAwayActions {
        val stateValue = mutableStateOf(initial)
        override val state: TodayAwayState get() = stateValue.value
        var backCalls = 0
        var changeCalls = 0
        var changedId: String? = null

        override fun imBack() {
            if (state.busy) return
            backCalls++
            stateValue.value = TodayAwayState(busy = true)
        }

        override fun change(stretchId: String?) {
            changeCalls++
            changedId = stretchId
        }
    }

    private fun data(vararg stretches: AwayStretch) = TodayData(
        plants = listOf(Plant("p", nickname = "Fern")),
        stretches = stretches.toList(),
    )

    private fun one(kind: AwayKind = AwayKind.Away) = data(
        AwayStretch("trip", day(-2), day(3), kind),
    )

    private fun show(data: TodayData, actions: TodayAwayActions?) {
        val ui = data.ready()
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    TodayScreen(ui, onStartRound = null, awayActions = actions)
                }
            }
        }
    }

    @Test
    fun anEditorGetsBothButtonsAndChangeNamesTheOnlyStretch() {
        val actions = Actions(canEdit = true)
        show(one(), actions)

        app.onNodeWithText("I'm back").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        app.onNodeWithText("Change").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()

        assertEquals(1, actions.changeCalls)
        assertEquals("trip", actions.changedId)
    }

    @Test
    fun quietTimeHasBothButtonsToo() {
        show(one(AwayKind.Quiet), Actions(canEdit = true))

        app.onNodeWithText("Quiet time").assertIsDisplayed()
        app.onNodeWithText("I'm back").assertIsDisplayed()
        app.onNodeWithText("Change").assertIsDisplayed()
    }

    @Test
    fun aViewerAndAHelperGetNoButtons() {
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            val active = ActiveRecords(login = Login("synthetic"), role = role)
            show(one(), Actions(canEdit = active.canEdit))
            app.onNodeWithText("I'm back").assertDoesNotExist()
            app.onNodeWithText("Change").assertDoesNotExist()
        }
    }

    @Test
    fun aDoubleTapSavesOnceAndTheButtonIsOffWhileBusy() {
        val actions = Actions(canEdit = true)
        show(one(), actions)

        app.onNodeWithText("I'm back").performClick()
        app.onNodeWithText("I'm back").performClick()
        app.waitForIdle()

        app.onNodeWithText("I'm back").assertIsNotEnabled()
        assertEquals(1, actions.backCalls)
    }

    @Test
    fun aFailureShowsWordsUnderTheButtons() {
        val actions = Actions(canEdit = true, initial = TodayAwayState(failed = true))
        show(one(), actions)

        app.onNodeWithText("Couldn't save that. Try again.").assertIsDisplayed()
        app.onNodeWithText("The database failed").assertDoesNotExist()
        app.onNodeWithText("I'm back").assertIsEnabled()
    }

    @Test
    fun changeNamesNoStretchWhenTheSpanHasTwo() {
        val actions = Actions(canEdit = true)
        show(
            data(
                AwayStretch("one", day(-2), day(2)),
                AwayStretch("two", day(2), day(5)),
            ),
            actions,
        )

        app.onNodeWithText("Change").performClick()

        assertEquals(1, actions.changeCalls)
        assertNull(actions.changedId)
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun danishButtonsAndError() {
        val actions = Actions(canEdit = true, initial = TodayAwayState(failed = true))
        show(one(), actions)

        app.onNodeWithText("Jeg er tilbage").assertIsDisplayed()
        app.onNodeWithText("Ændr").assertIsDisplayed()
        app.onNodeWithText("Kunne ikke gemme det. Prøv igen.").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rGB-w360dp-h720dp-night", fontScale = 2.0f)
    fun largeTextInDarkModeKeepsBothControlsUsable() {
        show(one(), Actions(canEdit = true))

        app.onNodeWithText("I'm back").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        app.onNodeWithText("Change").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    }
}
