package app.stikling.edits

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditConflict
import app.stikling.core.edits.EditQuestion

/**
 * What one form asks before it can be saved, and what the person has answered. A page's ViewModel keeps it, so turning the
 * phone doesn't take the question away.
 */
@Stable
internal class FormQuestion {
    var question by mutableStateOf<EditQuestion?>(null)
        private set
    var answers by mutableStateOf(EditAnswers())
        private set

    /** Goes up each time saving stops to ask, which is when the question has to be brought into view. */
    var times by mutableIntStateOf(0)
        private set

    /** The names of what the person has saved again without choosing. */
    var skipped by mutableStateOf<Set<String>>(emptySet())
        private set

    fun ask(next: EditQuestion) {
        val open = (question as? EditQuestion.Newer)?.conflicts.orEmpty().filter { choice(it) == null }.map { it.unit.name }.toSet()
        skipped = (next as? EditQuestion.Newer)?.conflicts.orEmpty().filter { it.choice == null }
            .map { it.unit.name }.filter { it in open }.toSet()
        question = next
        times++
    }

    /** What is picked for [conflict]. An answer that was given for other values doesn't count. */
    fun choice(conflict: EditConflict): EditChoice? = answers.picks[conflict.unit.name]
        ?.takeIf { it.mine == conflict.mine && it.newer == conflict.newer }?.choice ?: conflict.choice

    fun pick(conflict: EditConflict, choice: EditChoice) {
        answers = answers.pick(conflict, choice)
    }

    fun bringBack() {
        answers = answers.copy(bringBack = true)
    }

    /** The question goes away, but what was answered still counts. For when something else is wrong with the form. */
    fun hide() {
        question = null
        skipped = emptySet()
    }

    /** For a form that opens or closes. */
    fun clear() {
        hide()
        answers = EditAnswers()
    }
}
