package app.stikling.round

import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent as ComposeKeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The keys of a round, as the web's GoingRound takes them. Only a card that shows the meter takes a reading. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoundKeysTest {
    private fun down(code: Int, meta: Int = 0) = ComposeKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta))
    private fun up(code: Int) = ComposeKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, code, 0))

    @Test fun digitsAnswerOnlyOnACardThatShowsTheMeterAndZeroIsTen() {
        for ((code, reading) in listOf(
            KeyEvent.KEYCODE_0 to 10, KeyEvent.KEYCODE_1 to 1, KeyEvent.KEYCODE_5 to 5, KeyEvent.KEYCODE_9 to 9,
        )) {
            assertEquals(RoundKeyAnswer.Reading, RoundKeys.answer(down(code), showReadings = true, busy = false, canGoBack = true))
            assertNull(RoundKeys.answer(down(code), showReadings = false, busy = false, canGoBack = true))
            assertEquals(reading, RoundKeys.readingOf(Key(code)))
        }
    }

    @Test fun lettersAndArrowsMoveTheRoundAndBackOnlyWhileThereIsSomewhereToGoBackTo() {
        for ((code, answer) in listOf(
            KeyEvent.KEYCODE_W to RoundKeyAnswer.Water,
            KeyEvent.KEYCODE_L to RoundKeyAnswer.LookedOver,
            KeyEvent.KEYCODE_S to RoundKeyAnswer.Skip,
            KeyEvent.KEYCODE_DPAD_RIGHT to RoundKeyAnswer.Skip,
            KeyEvent.KEYCODE_DPAD_LEFT to RoundKeyAnswer.Back,
        )) {
            assertEquals(answer, RoundKeys.answer(down(code), showReadings = false, busy = false, canGoBack = true))
        }
        assertNull("Back answers nothing on the first card",
            RoundKeys.answer(down(KeyEvent.KEYCODE_DPAD_LEFT), showReadings = true, busy = false, canGoBack = false))
        // Each answer reaches the round actions by its own name
        val actions = Recording()
        RoundKeys.send(actions, RoundKeyAnswer.Water, Key(KeyEvent.KEYCODE_W))
        RoundKeys.send(actions, RoundKeyAnswer.LookedOver, Key(KeyEvent.KEYCODE_L))
        RoundKeys.send(actions, RoundKeyAnswer.Skip, Key(KeyEvent.KEYCODE_S))
        RoundKeys.send(actions, RoundKeyAnswer.Back, Key(KeyEvent.KEYCODE_DPAD_LEFT))
        RoundKeys.send(actions, RoundKeyAnswer.Reading, Key(KeyEvent.KEYCODE_0))
        RoundKeys.send(actions, RoundKeyAnswer.Reading, Key(KeyEvent.KEYCODE_4))
        assertEquals(listOf("water", "lookedOver", "skip", "back", "reading 10", "reading 4"), actions.calls)
    }

    @Test fun arrowsLeaveFocusNavigationAloneOnAControlOrADirectionalPad() {
        for (code in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)) {
            assertNull(RoundKeys.answer(down(code), true, false, true, arrows = false))
            val pad = KeyEvent(KeyEvent.ACTION_DOWN, code).apply { source = InputDevice.SOURCE_DPAD }
            assertNull(RoundKeys.answer(ComposeKeyEvent(pad), true, false, true))
        }
    }

    @Test fun aRepeatFromAHeldKeyAnswersNothing() {
        // A held W sends more key-down events until it is let go, and only the first answers the card
        val held = ComposeKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_W, 1, 0))
        assertNull(RoundKeys.answer(held, showReadings = true, busy = false, canGoBack = true))
        assertEquals(RoundKeyAnswer.Water,
            RoundKeys.answer(down(KeyEvent.KEYCODE_W), showReadings = true, busy = false, canGoBack = true))
    }

    @Test fun aBusyRoundAKeyUpACtrlComboAndAnyOtherKeyAnswerNothing() {
        assertNull(RoundKeys.answer(down(KeyEvent.KEYCODE_W), showReadings = true, busy = true, canGoBack = true))
        assertNull(RoundKeys.answer(up(KeyEvent.KEYCODE_W), showReadings = true, busy = false, canGoBack = true))
        assertNull(RoundKeys.answer(down(KeyEvent.KEYCODE_W, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON),
            showReadings = true, busy = false, canGoBack = true))
        assertNull(RoundKeys.answer(down(KeyEvent.KEYCODE_W, KeyEvent.META_ALT_ON), showReadings = true, busy = false, canGoBack = true))
        assertNull(RoundKeys.answer(down(KeyEvent.KEYCODE_A), showReadings = true, busy = false, canGoBack = true))
        assertNull(RoundKeys.answer(down(KeyEvent.KEYCODE_ENTER), showReadings = true, busy = false, canGoBack = true))
    }

    private class Recording : RoundActions {
        val calls = mutableListOf<String>()
        override fun reading(value: Int) { calls += "reading $value" }
        override fun water() { calls += "water" }
        override fun lookedOver() { calls += "lookedOver" }
        override fun skip() { calls += "skip" }
        override fun back() { calls += "back" }
        override fun leaveOutHand(on: Boolean) = Unit
        override fun goThroughSkipped() = Unit
    }
}
