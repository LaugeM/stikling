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

    /** The opening of a form that this is asked in, for a page that has several forms after each other. */
    var form: String? = null
        private set

    private var focused = 0

    /** A form starts without the question of the one before it. The same one after the phone was turned keeps its own. */
    fun opened(id: String) {
        if (form == id) return
        form = id
        clear()
    }

    /** True from when saving stopped to ask until [tookFocus], so turning the phone after that doesn't move the focus again. */
    val wantsFocus get() = focused != times

    fun tookFocus() {
        focused = times
    }

    fun ask(next: EditQuestion) {
        val open = (question as? EditQuestion.Newer)?.conflicts.orEmpty().filter { choice(it) == null }.map { it.unit.name }.toSet()
        skipped = (next as? EditQuestion.Newer)?.conflicts.orEmpty().filter { it.choice == null }
            .map { it.unit.name }.filter { it in open }.toSet()
        question = next
        times++
    }

    /** What is picked for [conflict]. An answer that was given for other values doesn't count. */
    fun choice(conflict: EditConflict): EditChoice? = answers.picks[conflict.unit.name]
        ?.takeIf { it.mine == conflict.mine && it.newer == conflict.newer && it.loses.containsAll(conflict.loses[it.choice].orEmpty()) }
        ?.choice ?: conflict.choice

    fun pick(conflict: EditConflict, choice: EditChoice) {
        answers = answers.pick(conflict, choice)
    }

    /** New input supersedes a version choice for that unit only. The next locked save asks about its current values. */
    fun reconsider(units: Set<String>) {
        if (answers.picks.keys.any { it in units }) answers = answers.copy(picks = answers.picks - units)
        val current = question as? EditQuestion.Newer ?: return
        val stillShown = current.conflicts.filterNot { it.unit.name in units }
        if (stillShown.size == current.conflicts.size) return
        if (stillShown.isEmpty()) hide() else {
            question = current.copy(conflicts = stillShown)
            skipped -= units
        }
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
