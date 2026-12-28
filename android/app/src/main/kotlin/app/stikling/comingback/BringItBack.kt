package app.stikling.comingback

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.timeline.BringBack
import app.stikling.core.timeline.BringBackChoice
import app.stikling.core.care.TimelineKind
import app.stikling.core.timeline.nextYear
import app.stikling.plants.Choice
import app.stikling.plants.DayField
import app.stikling.plants.DiaryText
import app.stikling.plants.ProblemLine
import app.stikling.propagations.LinkButton
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/**
 * Whether an entry is still a note once the correction sheet is saved, so its day to come back counts. When an
 * editor corrects it and leaves no text, only its photos are left and it becomes an entry of photos.
 */
internal fun staysNote(kind: TimelineKind?, text: String, corrected: Boolean, isEditor: Boolean) =
    kind == TimelineKind.Note && (text.isNotBlank() || !corrected || !isEditor)

/**
 * BringItBack.razor: a note comes back on Today the same day next year, or on a day that is picked.
 * [noteDay] is the day the note is from, and [stored] the day it already comes back.
 */
@Composable
internal fun BringItBack(
    choice: BringBackChoice, noteDay: LocalDate, stored: LocalDate?, today: LocalDate, words: DiaryText,
    enabled: Boolean, change: (BringBackChoice) -> Unit,
) {
    val label = stringResource(R.string.coming_back_label)
    if (choice.mode == BringBack.No) {
        LinkButton(label, enabled) { change(choice.picking(BringBack.SameDayNextYear, noteDay, today)) }
        return
    }
    fun pick(mode: BringBack) {
        if (enabled) change(choice.picking(mode, noteDay, today))
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice(choice.mode == BringBack.SameDayNextYear, stringResource(R.string.coming_back_same_day)) {
                pick(BringBack.SameDayNextYear)
            }
            Choice(choice.mode == BringBack.OnADay, stringResource(R.string.coming_back_on_a_day)) { pick(BringBack.OnADay) }
        }
        if (choice.mode == BringBack.OnADay) {
            val day = choice.picked ?: nextYear(noteDay, today)
            // A stored day that has come stays, so the calendar starts at it
            val earliest = stored?.takeIf { it <= today } ?: today.plus(1, DateTimeUnit.DAY)
            DayField(stringResource(R.string.coming_back_day), words.date(day, today), day, today, null, earliest) {
                if (enabled) change(choice.copy(picked = it))
            }
        } else {
            choice.resolve(noteDay, today)?.let { Text(words.date(it, today), style = MaterialTheme.typography.bodyLarge) }
        }
        LinkButton(stringResource(R.string.coming_back_no), enabled) { change(BringBackChoice()) }
        if (!choice.isValid(noteDay, today, stored)) ProblemLine(stringResource(R.string.coming_back_pick))
    }
}

@Composable
internal fun DraftReminder(choice: BringBackChoice) {
    when (choice.mode) {
        BringBack.No -> Text(stringResource(R.string.coming_back_no))
        BringBack.SameDayNextYear -> Text(stringResource(R.string.coming_back_same_day))
        BringBack.OnADay -> {
            Text(stringResource(R.string.coming_back_on_a_day))
            choice.picked?.let { Text(it.toString()) }
        }
    }
}
