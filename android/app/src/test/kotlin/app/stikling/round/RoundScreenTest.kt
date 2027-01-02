package app.stikling.round

import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.MainActivity
import app.stikling.Restart
import app.stikling.StiklingTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoundScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val calls = mutableListOf<String>()
    private val actions = object : RoundActions {
        override fun reading(value: Int) { calls += "reading" }
        override fun water() { calls += "water" }
        override fun lookedOver() { calls += "lookedOver" }
        override fun skip() { calls += "skip" }
        override fun back() { calls += "back" }
        override fun leaveOutHand(on: Boolean) = Unit
        override fun goThroughSkipped() = Unit
    }

    private fun going(key: String, step: Int) = RoundUi.Going(
        title = "Due for water", position = "${step + 1} of 2", step = step, total = 2, canGoBack = step > 0,
        heading = null,
        card = RoundCardUi(
            key = key, name = "Fern $key", italicName = false, species = null, isPropagation = false,
            lines = emptyList(), dormant = false, dormantLabel = null, showReadings = false, reading = null,
            waterLabel = "Watered", watered = false, lookedOver = false, description = "Fern $key",
        ),
        busy = false, status = null, leaveOutHand = null,
    )

    @Test
    @Config(qualifiers = "en-rGB-w412dp-h907dp-keysexposed-qwerty")
    fun aKeyAnswersOnlyOnceItsCardHasSettled() {
        val state = mutableStateOf<RoundUi>(going("a", 0))
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    val shown by state
                    RoundScreen(shown, actions, onClose = {})
                }
            }
        }
        app.mainClock.advanceTimeBy(1_000)
        app.onRoot().performKeyInput { keyDown(Key.W); keyUp(Key.W) }
        app.waitForIdle()
        assertEquals(listOf("water"), calls)

        // The next card is on its way in when the second press of a quick typist lands
        app.mainClock.autoAdvance = false
        app.runOnUiThread {
            state.value = going("b", 1)
            Snapshot.sendApplyNotifications()
        }
        app.mainClock.advanceTimeBy(80)
        app.onNodeWithText("Fern b", useUnmergedTree = true).assertExists()
        app.onRoot().performKeyInput { keyDown(Key.W); keyUp(Key.W) }
        app.mainClock.advanceTimeBy(32)
        assertEquals(listOf("water"), calls)

        // Once it has settled it answers as usual
        app.mainClock.advanceTimeBy(1_000)
        app.onRoot().performKeyInput { keyDown(Key.W); keyUp(Key.W) }
        app.mainClock.advanceTimeBy(100)
        assertEquals(listOf("water", "water"), calls)
    }

    @Test
    @Config(qualifiers = "en-rGB-w412dp-h907dp-keysexposed-qwerty")
    fun arrowsFollowFocusToTheNextDescriptionButLeaveMeterNavigationAlone() {
        // A chip only takes focus while the phone is used with keys, and a test starts in touch mode
        val keys = object : InputModeManager {
            override val inputMode = InputMode.Keyboard
            override fun requestInputMode(inputMode: InputMode) = inputMode == InputMode.Keyboard
        }
        val state = mutableStateOf(going("a", 0))
        app.activityRule.scenario.onActivity {
            it.setContent {
                CompositionLocalProvider(LocalInputModeManager provides keys) {
                    StiklingTheme { RoundScreen(state.value, actions, onClose = {}) }
                }
            }
        }
        fun right() {
            app.onRoot().performKeyInput { keyDown(Key.DirectionRight); keyUp(Key.DirectionRight) }
            app.waitForIdle()
        }
        app.mainClock.advanceTimeBy(1_000)
        right()
        assertEquals(listOf("skip"), calls)
        val next = going("b", 1)
        app.runOnIdle { state.value = next.copy(card = next.card.copy(showReadings = true)) }
        app.mainClock.advanceTimeBy(1_000)
        app.onNodeWithContentDescription("Fern b").assertIsFocused()
        right()
        assertEquals(listOf("skip", "skip"), calls)
        val chip = app.onNodeWithText("1")
        chip.performSemanticsAction(SemanticsActions.RequestFocus)
        chip.assertIsFocused()
        right()
        assertEquals(listOf("skip", "skip"), calls)
    }

    @Test
    fun aSecondTapOnACardThatIsStillSlidingInAnswersNothing() {
        val state = mutableStateOf<RoundUi>(going("a", 0))
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    val shown by state
                    RoundScreen(shown, actions, onClose = {})
                }
            }
        }
        app.onNodeWithText("Watered").performClick()
        app.waitForIdle()
        assertEquals(listOf("water"), calls)

        // The next card is on its way in when the second tap of a double tap lands
        app.mainClock.autoAdvance = false
        state.value = going("b", 1)
        app.mainClock.advanceTimeBy(80)
        val buttons = app.onAllNodesWithText("Watered")
        for (index in 0 until buttons.fetchSemanticsNodes().size) buttons[index].performClick()
        app.mainClock.advanceTimeBy(32)
        assertEquals(listOf("water"), calls)

        // Once it has settled it answers as usual
        app.mainClock.advanceTimeBy(1_000)
        app.onNodeWithText("Watered").performClick()
        app.mainClock.advanceTimeBy(100)
        assertEquals(listOf("water", "water"), calls)
    }

    @Test
    @Config(qualifiers = "en-rGB-w412dp-h300dp")
    fun thePageStaysWhereItWasWhenItStartsOver() {
        val state = mutableStateOf<RoundUi>(going("a", 0))
        val restart = Restart(app)
        restart.show {
            val now by state
            RoundScreen(now, actions, onClose = {})
        }
        app.onNodeWithText("Watered").assertIsNotDisplayed()
        app.onNodeWithText("Watered").performScrollTo().assertIsDisplayed()

        restart.stop()
        state.value = RoundUi.Loading
        restart.start()
        app.waitForIdle()
        state.value = going("a", 0)

        app.onNodeWithText("Watered").assertIsDisplayed()
    }

    private fun checkBackButtons(origin: RoomRoundOrigin, name: String?, label: String, description: String) {
        val state = mutableStateOf<RoundUi>(going("a", 0).copy(backPlaceName = name))
        var closes = 0
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    val shown by state
                    RoundScreen(shown, actions, onClose = { closes++ }, origin = origin)
                }
            }
        }
        // The small top button has the web's named label and a localized spoken destination.
        app.onNodeWithText(label).assertIsDisplayed()
        app.onNodeWithContentDescription(description).performClick()
        assertEquals(1, closes)
        app.runOnIdle { state.value = RoundUi.Empty("Empty", "No plants", name) }
        app.onNodeWithText(label).assertIsDisplayed()
        app.onNodeWithContentDescription(description).assertIsDisplayed()
        app.onNodeWithText(description).performScrollTo().performClick()
        assertEquals(2, closes)
        app.runOnIdle {
            state.value = RoundUi.Done(
                "Done", emptyList(), null, null, null, false, null, backPlaceName = name,
            )
        }
        app.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        app.onNodeWithText(description).performScrollTo().performClick()
        assertEquals(3, closes)
        if (origin != RoomRoundOrigin.Other) {
            app.onNodeWithText("Today").assertDoesNotExist()
            app.onNodeWithText("I dag").assertDoesNotExist()
        }
    }

    @Test fun wholeRoomMapRoundNamesTheRoomOnEveryBackButton() {
        checkBackButtons(RoomRoundOrigin.Map, "Kitchen", "Kitchen", "Back to Kitchen")
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun spotMapRoundNamesTheOriginalSpotInDanishOnEveryBackButton() {
        checkBackButtons(RoomRoundOrigin.Map, "Køkken / Vindue", "Køkken / Vindue", "Tilbage til Køkken / Vindue")
    }

    @Test fun roundStartedOnASpotNamesThePlaceOnEveryBackButton() {
        checkBackButtons(RoomRoundOrigin.RoomPage, "Hall / Shelf", "Hall / Shelf", "Back to Hall / Shelf")
    }

    @Test fun todaysRoundStillSaysTodayOnEveryBackButton() {
        checkBackButtons(RoomRoundOrigin.Other, null, "Today", "Back to Today")
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun todaysRoundStillSaysTodayInDanish() {
        checkBackButtons(RoomRoundOrigin.Other, null, "I dag", "Tilbage til I dag")
    }
}
