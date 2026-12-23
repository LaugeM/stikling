package app.stikling.promises

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.FormSheet
import app.stikling.R
import app.stikling.core.model.PromiseState
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.promises.PromiseCard
import app.stikling.core.promises.PromiseCardDraft
import app.stikling.core.promises.PromiseCardRow
import app.stikling.core.promises.PromiseRefused
import app.stikling.plants.ControlShape
import app.stikling.plants.ProblemLine
import app.stikling.rooms.Hint
import app.stikling.rooms.PickChip
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What is typed in the form, kept through a turn of the phone and a failed save. */
@Serializable
internal data class PromiseDraft(
    val to: String = "",
    val count: String = "",
    val price: String = "",
    val state: String = PromiseState.Reserved.name,
    val note: String = "",
    /** The price as the form opened with it, so an untouched price is saved as it was stored. */
    val openedPrice: String = "",
) {
    val pickedState: PromiseState get() = PromiseState.valueOf(state)

    /** The price to save: the stored one when the box was not touched, else what was typed. */
    fun savedPrice(danish: Boolean): String? {
        if (price == openedPrice) return openedPrice.ifEmpty { null }
        return PlantFormUnits(danish = danish).inOwnMarks(price)?.takeUnless { it.startsWith('-') }
    }

    fun toCardDraft(danish: Boolean): PromiseCardDraft = PromiseCardDraft(
        to = to.trim().ifEmpty { null },
        count = count.toIntOrNull(),
        price = savedPrice(danish),
        state = pickedState,
        note = note.trim().ifEmpty { null },
    )

    companion object {
        val Saver = Saver<PromiseDraft?, String>(
            { it?.let { draft -> Json.encodeToString(PromiseDraft.serializer(), draft) } },
            { Json.decodeFromString(PromiseDraft.serializer(), it) },
        )

        fun new() = PromiseDraft()

        fun of(row: PromiseCardRow, danish: Boolean): PromiseDraft {
            val price = row.price.orEmpty()
            return PromiseDraft(
                to = row.promise.to.orEmpty(),
                count = row.promise.count?.toString().orEmpty(),
                price = displayPrice(price, danish),
                state = (row.promise.state ?: PromiseState.Reserved).name,
                note = row.note.orEmpty(),
                openedPrice = displayPrice(price, danish),
            )
        }
    }
}

/** The text for a refused write, in the words of the language. */
@Composable
internal fun promiseProblemText(problem: PromiseProblem): String {
    val refused = problem.refused ?: return stringResource(R.string.act_save_failed)
    return when (refused) {
        is PromiseRefused.Stale -> stringResource(R.string.promises_sellers_promises_err_stale)
        is PromiseRefused.Settled -> stringResource(R.string.promises_sellers_promises_err_settled)
        is PromiseRefused.NotOpen -> stringResource(R.string.promises_sellers_promises_err_not_open)
        is PromiseRefused.SubjectGone -> stringResource(R.string.promises_sellers_promises_err_not_found)
        is PromiseRefused.UsedUp -> stringResource(R.string.promises_sellers_promises_err_used_up)
        is PromiseRefused.TooMany -> if (refused.left <= 0)
            stringResource(R.string.promises_sellers_promises_err_all_reserved)
        else
            pluralStringResource(R.plurals.promises_sellers_promises_err_only_left, refused.left, refused.left)
    }
}

/**
 * The form for a new or an edited promise, as a sheet. To, how many (not on a plant), the asking
 * price with its hint, where it stands as a group of choices, and a note. Errors are told in words
 * under the box they belong to. What is typed survives a turn of the phone and a failed save, and
 * closing with something typed asks first.
 */
@Composable
internal fun PromiseFormSheet(
    card: PromiseCard,
    draft: PromiseDraft,
    editing: Boolean,
    danish: Boolean,
    busy: Boolean,
    problem: PromiseProblem?,
    change: (PromiseDraft) -> Unit,
    close: () -> Unit,
    submit: () -> Unit,
) {
    // Client-side validation, so the errors are under the box they belong to
    val toError = draft.to.trim().let {
        when {
            it.isEmpty() -> stringResource(R.string.promises_sellers_promises_err_needs_to)
            it.length > 120 -> stringResource(R.string.promises_sellers_promises_err_to_too_long)
            else -> null
        }
    }
    val countError = if (!card.asksCount) null else draft.count.let {
        if (it.isBlank()) null
        else it.toIntOrNull()?.let { n -> if (n < 1) stringResource(R.string.promises_sellers_promises_err_count) else null }
            ?: stringResource(R.string.promises_sellers_promises_err_count)
    }
    val priceError = if (draft.price.isBlank() || draft.price == draft.openedPrice) null
    else PlantFormUnits(danish = danish).inOwnMarks(draft.price)?.let {
        if (it.startsWith('-')) stringResource(R.string.promises_sellers_promises_err_price) else null
    } ?: stringResource(R.string.promises_sellers_promises_err_price)

    val ready = toError == null && countError == null && priceError == null
    val changed = draft.to.isNotBlank() || draft.count.isNotBlank() || draft.note.isNotBlank() ||
        draft.price != draft.openedPrice || draft.pickedState != PromiseState.Reserved

    FormSheet(close, changed = changed && !busy, saving = busy) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text(stringResource(R.string.promises_sellers_promises_form_heading),
                Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)

            // To
            OutlinedTextField(
                value = draft.to,
                onValueChange = { if (!busy) change(draft.copy(to = it)) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.promises_sellers_promises_to)) },
                singleLine = true,
                enabled = !busy,
                isError = toError != null,
                supportingText = toError?.let { { Text(it) } },
                shape = ControlShape,
            )

            // How many, not on a plant
            if (card.asksCount) {
                OutlinedTextField(
                    value = draft.count,
                    onValueChange = { if (!busy) change(draft.copy(count = it)) },
                    Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.promises_sellers_promises_how_many)) },
                    placeholder = { Text(stringResource(R.string.plant_page_optional)) },
                    singleLine = true,
                    enabled = !busy,
                    isError = countError != null,
                    supportingText = countError?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = ControlShape,
                )
            }

            // Asking price, with its hint
            OutlinedTextField(
                value = draft.price,
                onValueChange = { if (!busy) change(draft.copy(price = it)) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.promises_sellers_promises_price)) },
                placeholder = { Text(stringResource(R.string.plant_page_optional)) },
                singleLine = true,
                enabled = !busy,
                isError = priceError != null,
                supportingText = priceError?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                shape = ControlShape,
            )
            Hint(stringResource(R.string.promises_sellers_promises_price_hint))

            // Where it stands, as a group of choices
            val stateLabel = stringResource(R.string.promises_sellers_promises_state)
            Text(stateLabel, Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge)
            FlowRow(Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = stateLabel },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (choice in card.choices) {
                    PickChip(promiseStateText(choice), draft.pickedState == choice,
                        { if (!busy) change(draft.copy(state = choice.name)) }, enabled = !busy)
                }
            }

            // Note
            OutlinedTextField(
                value = draft.note,
                onValueChange = { if (!busy) change(draft.copy(note = it)) },
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.plant_page_note)) },
                placeholder = { Text(stringResource(R.string.plant_page_optional)) },
                minLines = 2,
                enabled = !busy,
                shape = ControlShape,
            )

            // A refused write says why, above the buttons
            problem?.let { ProblemLine(promiseProblemText(it)) }

            Button(submit, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = ready && !busy, shape = ControlShape) {
                Text(stringResource(R.string.plant_page_save))
            }
        }
    }
}

/**
 * Handing a promise over, as a sheet. The question with the name, the switch "They paid" only when
 * there is a price, the note about what happens to the plant or the batch, and the error in the sheet.
 */
@Composable
internal fun PromiseHandOverSheet(
    row: PromiseCardRow,
    danish: Boolean,
    paid: Boolean,
    busy: Boolean,
    problem: PromiseProblem?,
    setPaid: (Boolean) -> Unit,
    close: () -> Unit,
    submit: () -> Unit,
) {
    FormSheet(close, saving = busy) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text(stringResource(R.string.promises_sellers_promises_hand_over),
                Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)

            Text(stringResource(R.string.promises_sellers_promises_hand_over_question, row.promise.to.orEmpty()))

            // "They paid" only when there is a price
            row.price?.let { price ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Switch(checked = paid, onCheckedChange = { if (!busy) setPaid(it) }, enabled = !busy)
                    Text(stringResource(R.string.promises_sellers_promises_they_paid, displayPrice(price, danish)),
                        Modifier.weight(1f))
                }
            }

            Hint(handOverNote(row))

            problem?.let { ProblemLine(promiseProblemText(it)) }

            Button(submit, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !busy, shape = ControlShape) {
                Text(stringResource(R.string.promises_sellers_promises_hand_over))
            }
        }
    }
}

/** Deleting a promise asks first, as the app's other pages do. */
@Composable
internal fun PromiseDeleteDialog(
    row: PromiseCardRow,
    busy: Boolean,
    problem: PromiseProblem?,
    close: () -> Unit,
    submit: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = close,
        confirmButton = {
            TextButton(submit, enabled = !busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text(stringResource(R.string.plant_page_delete_yes))
            }
        },
        dismissButton = {
            TextButton(close, enabled = !busy) { Text(stringResource(R.string.plant_page_keep)) }
        },
        title = { Text(stringResource(R.string.plant_page_delete_yes), style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.promises_sellers_promises_delete_confirm))
                problem?.let { ProblemLine(promiseProblemText(it)) }
            }
        },
        containerColor = MaterialTheme.colorScheme.surface,
    )
}
