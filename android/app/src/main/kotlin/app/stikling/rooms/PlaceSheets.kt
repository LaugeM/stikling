package app.stikling.rooms

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.rooms.LightChecks
import app.stikling.core.rooms.LightGuess
import app.stikling.core.rooms.PlaceDetails
import app.stikling.core.rooms.Shade
import app.stikling.core.rooms.SunHours
import app.stikling.core.rooms.WindowDistance

/** The answers of the light check while its sheet is open. */
internal data class LightAnswers(val sun: SunHours? = null, val distance: WindowDistance? = null, val shade: Shade? = null) : java.io.Serializable

/** What was answered on the sheet. A question left as it is saved shows what is saved, also when that changes meanwhile. */
internal data class LightDraft(
    private val answers: LightAnswers = LightAnswers(), private val sun: Boolean = false, private val distance: Boolean = false, private val shade: Boolean = false,
) : java.io.Serializable {
    fun over(saved: LightAnswers) = LightAnswers(if (sun) answers.sun else saved.sun, if (distance) answers.distance else saved.distance,
        if (shade) answers.shade else saved.shade)

    fun answer(now: LightAnswers, saved: LightAnswers) =
        LightDraft(now, now.sun != saved.sun, now.distance != saved.distance, now.shade != saved.shade)
}

internal val PlaceDetails.light get() = LightAnswers(sunHours, fromWindow, inTheWay)

/** The box for adding or renaming a room or spot. A blank name can't be saved. */
@Composable
internal fun ColumnScope.NameForm(
    label: String,
    draft: String,
    onDraft: (String) -> Unit,
    message: String?,
    busy: Boolean,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    question: @Composable () -> Unit = {},
) {
    val focus = remember { FocusRequester() }
    // The box is ready to type in once it has been drawn
    LaunchedEffect(focus) { focus.requestFocus() }
    // The cursor starts after the name, so a letter typed first doesn't end up in front of it
    var field by remember { mutableStateOf(TextFieldValue(draft, TextRange(draft.length))) }
    if (field.text != draft) field = TextFieldValue(draft, TextRange(draft.length))
    OutlinedTextField(
        field,
        {
            field = it
            if (it.text != draft) onDraft(it.text)
        },
        Modifier.fillMaxWidth().focusRequester(focus),
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (!busy && draft.isNotBlank()) onSave() }),
    )
    message?.let { Message(it, error = true) }
    question()
    FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MainButton(stringResource(R.string.rooms_save), onSave, enabled = !busy && draft.isNotBlank())
        LinkButton(stringResource(R.string.rooms_cancel), onCancel, enabled = !busy)
    }
}

/** A question before something that can't be taken back. */
@Composable
internal fun ColumnScope.Question(
    text: String?,
    hint: String?,
    answer: String,
    message: String?,
    busy: Boolean,
    onAnswer: () -> Unit,
    onCancel: () -> Unit,
) {
    text?.let {
        Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
    }
    hint?.let { Hint(it) }
    message?.let { Message(it, error = true) }
    FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MainButton(answer, onAnswer, enabled = !busy)
        LinkButton(stringResource(R.string.rooms_cancel), onCancel, enabled = !busy)
    }
}

/** One row per thing to do with the place. */
@Composable
internal fun ActionRow(title: String, detail: String, onClick: () -> Unit, enabled: Boolean = true) {
    Column(
        Modifier.fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { }
            .heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The three questions about the light. They never change a plant. */
@Composable
internal fun ColumnScope.LightForm(
    placeName: String,
    answers: LightAnswers,
    onAnswers: (LightAnswers) -> Unit,
    message: String?,
    busy: Boolean,
    onSave: () -> Unit,
) {
    Hint(stringResource(R.string.rooms_light_intro, placeName))
    Question(stringResource(R.string.rooms_light_sun)) {
        val options = listOf(
            SunHours.None to R.string.rooms_sun_none,
            SunHours.UnderTwo to R.string.rooms_sun_under_two,
            SunHours.TwoToFour to R.string.rooms_sun_two_to_four,
            SunHours.OverFour to R.string.rooms_sun_over_four,
        )
        for ((value, label) in options) {
            PickChip(stringResource(label), answers.sun == value, { onAnswers(answers.copy(sun = value)) })
        }
    }
    Question(stringResource(R.string.rooms_light_distance)) {
        val options = listOf(
            WindowDistance.AtWindow to R.string.rooms_distance_at_window,
            WindowDistance.UnderOneMetre to R.string.rooms_distance_under_one,
            WindowDistance.OneToTwoMetres to R.string.rooms_distance_one_to_two,
            WindowDistance.OverTwoMetres to R.string.rooms_distance_over_two,
        )
        for ((value, label) in options) {
            PickChip(stringResource(label), answers.distance == value, { onAnswers(answers.copy(distance = value)) })
        }
    }
    Question(stringResource(R.string.rooms_light_shade)) {
        val options = listOf(
            Shade.Nothing to R.string.rooms_shade_nothing,
            Shade.Some to R.string.rooms_shade_some,
            Shade.Lots to R.string.rooms_shade_lots,
        )
        for ((value, label) in options) {
            PickChip(stringResource(label), answers.shade == value, { onAnswers(answers.copy(shade = value)) })
        }
    }
    val some = stringResource(R.string.rooms_shade_some) + ": " + stringResource(R.string.rooms_shade_some_example)
    val lots = stringResource(R.string.rooms_shade_lots) + ": " + stringResource(R.string.rooms_shade_lots_example)
    Hint(
        when (answers.shade) {
            Shade.Some -> some
            Shade.Lots -> lots
            else -> "$some. $lots."
        },
    )
    LightChecks.guess(answers.sun, answers.distance, answers.shade)?.let {
        Message(stringResource(R.string.rooms_light_summary, lightLevel(it)), error = false)
    }
    message?.let { Message(it, error = true) }
    FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MainButton(stringResource(R.string.rooms_save), onSave, enabled = !busy)
        if (answers.sun != null || answers.distance != null || answers.shade != null) {
            LinkButton(
                stringResource(R.string.rooms_light_clear),
                { onAnswers(LightAnswers(null, null, null)) },
                enabled = !busy,
            )
        }
    }
}

@Composable
private fun Question(question: String, choices: @Composable () -> Unit) {
    Text(
        question,
        Modifier.padding(top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        choices()
    }
}

@Composable
internal fun lightLevel(level: LightGuess) = stringResource(
    when (level) {
        LightGuess.Low -> R.string.rooms_level_low
        LightGuess.Medium -> R.string.rooms_level_medium
        LightGuess.BrightIndirect -> R.string.rooms_level_bright_indirect
        LightGuess.DirectSun -> R.string.rooms_level_direct_sun
    },
)
