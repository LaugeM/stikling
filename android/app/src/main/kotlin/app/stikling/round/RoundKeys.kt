package app.stikling.round

import android.view.InputDevice
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/**
 * The keys of a round, as the web app's GoingRound reads them: digits for a reading, W for watered,
 * L for looked over, S and the arrows to move. Only a top watered card takes a reading, and 0 is 10.
 */
internal enum class RoundKeyAnswer { Reading, Water, LookedOver, Skip, Back }

internal object RoundKeys {
    private val digits = mapOf(
        Key.Zero to 10, Key.One to 1, Key.Two to 2, Key.Three to 3, Key.Four to 4,
        Key.Five to 5, Key.Six to 6, Key.Seven to 7, Key.Eight to 8, Key.Nine to 9,
    )

    /** A reading from a digit key, or null for any other key. */
    fun readingOf(key: Key): Int? = digits[key]

    /**
     * What the key answers on a card, or null when it answers nothing. Digits only answer on a card
     * that shows the meter, since no other card can be read.
     */
    fun answerOf(key: Key, showReadings: Boolean, canGoBack: Boolean): RoundKeyAnswer? = when {
        readingOf(key) != null -> if (showReadings) RoundKeyAnswer.Reading else null
        key == Key.W -> RoundKeyAnswer.Water
        key == Key.L -> RoundKeyAnswer.LookedOver
        key == Key.S || key == Key.DirectionRight -> RoundKeyAnswer.Skip
        key == Key.DirectionLeft -> if (canGoBack) RoundKeyAnswer.Back else null
        else -> null
    }

    /**
     * The answer to act on for [event], or null when the key does nothing. A round that is busy or
     * has nothing to answer never reacts, a key held with Ctrl, Alt or Meta is left to the system, and a
     * repeat from a key held down answers nothing, so one press is one answer.
     */
    fun answer(event: KeyEvent, showReadings: Boolean, busy: Boolean, canGoBack: Boolean, arrows: Boolean = true): RoundKeyAnswer? {
        if (busy || event.type != KeyEventType.KeyDown) return null
        if (event.nativeKeyEvent.repeatCount > 0) return null
        if (event.isCtrlPressed || event.isMetaPressed || event.isAltPressed) return null
        // Arrow presses on a child control and directional pads navigate focus.
        if (event.key == Key.DirectionLeft || event.key == Key.DirectionRight) {
            if (!arrows || event.nativeKeyEvent.isFromSource(InputDevice.SOURCE_DPAD)) return null
        }
        return answerOf(event.key, showReadings, canGoBack)
    }

    /** Sends the answer to [actions]: a reading from its digit when the card shows the meter. */
    fun send(actions: RoundActions, answer: RoundKeyAnswer, key: Key) {
        when (answer) {
            RoundKeyAnswer.Reading -> readingOf(key)?.let(actions::reading)
            RoundKeyAnswer.Water -> actions.water()
            RoundKeyAnswer.LookedOver -> actions.lookedOver()
            RoundKeyAnswer.Skip -> actions.skip()
            RoundKeyAnswer.Back -> actions.back()
        }
    }
}
