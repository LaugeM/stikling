package app.stikling.promises

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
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
import app.stikling.edits.FormQuestion
import app.stikling.edits.NewerVersion
import app.stikling.plantform.SwitchRow
import app.stikling.plants.ControlShape
import app.stikling.plants.ProblemLine
import app.stikling.rooms.Hint
import app.stikling.rooms.PickChip
import kotlin.uuid.Uuid
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What is typed in the form, kept through a turn of the phone and a failed save. */
@Serializable
internal data class PromiseDraft(
    val to: String = "",
    val count: String = "",
    val price: String = "",
    /** Null for a state that a newer version of the app wrote. */
    val state: String? = PromiseState.Reserved.name,
    val note: String = "",
    /** The price as it is stored, and as the form opened with it, so an untouched one is saved as it was. */
    val storedPrice: String? = null,
    val shownPrice: String = "",
    /** Save was tapped, so what is wrong is said under its box. */
    val tried: Boolean = false,
    /** The form as it opened, or null for a new promise. */
    val from: PromiseDraft? = null,
    /** The id a new promise is saved with, kept with what is typed. */
    val newId: String? = null,
) {
    val pickedState: PromiseState? get() = state?.let(PromiseState::valueOf)

    /** Whether closing would lose something. */
    val changed: Boolean get() = copy(tried = false, from = null, newId = null) != (from ?: PromiseDraft())

    /** The price to save: the stored one when the box was not touched, else what was typed. */
    fun savedPrice(danish: Boolean): String? = when {
        price == shownPrice -> storedPrice
        price.isBlank() -> null
        else -> PlantFormUnits(danish = danish).inOwnMarks(price)
    }

    fun toCardDraft(danish: Boolean): PromiseCardDraft = PromiseCardDraft(
        to = to.trim().ifEmpty { null },
        count = count.trim().toIntOrNull(),
        price = savedPrice(danish),
        state = pickedState,
        note = note.trim().ifEmpty { null },
    )

    companion object {
        /** An empty form for a new promise. */
        fun new() = PromiseDraft(newId = Uuid.random().toString())

        val Kept = Saver<PromiseDraft?, String>(
            { it?.let { draft -> Json.encodeToString(serializer(), draft) } },
            { Json.decodeFromString(serializer(), it) },
        )

        fun of(row: PromiseCardRow, danish: Boolean): PromiseDraft {
            val shown = displayPrice(row.price.orEmpty(), danish)
            val opened = PromiseDraft(
                to = row.promise.to.orEmpty(),
                count = row.promise.count?.toString().orEmpty(),
                price = shown,
                state = row.promise.state?.name,
                note = row.note.orEmpty(),
                storedPrice = row.price,
                shownPrice = shown,
            )
            return opened.copy(from = opened)
        }
    }
}

/** The text for a refused write, in the words of the language. */
@Composable
internal fun promiseProblemText(problem: PromiseProblem): String =
    problem.refused?.let { LocalResources.current.promiseRefusedText(it) } ?: stringResource(R.string.act_save_failed)

internal fun Resources.promiseRefusedText(refused: PromiseRefused): String = when (refused) {
    is PromiseRefused.Stale -> getString(R.string.promises_sellers_promises_err_stale)
    is PromiseRefused.Settled -> getString(R.string.promises_sellers_promises_err_settled)
    is PromiseRefused.NotOpen -> getString(R.string.promises_sellers_promises_err_not_open)
    is PromiseRefused.SubjectGone -> getString(R.string.promises_sellers_promises_err_not_found)
    is PromiseRefused.Future -> getString(R.string.promises_sellers_promises_err_future)
    is PromiseRefused.UsedUp -> getString(R.string.promises_sellers_promises_err_used_up)
    is PromiseRefused.TooMany -> if (refused.left <= 0) getString(R.string.promises_sellers_promises_err_all_reserved)
    else getQuantityString(R.plurals.promises_sellers_promises_err_only_left, refused.left, refused.left)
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
    danish: Boolean,
    busy: Boolean,
    problem: PromiseProblem?,
    question: FormQuestion,
    change: (PromiseDraft) -> Unit,
    close: () -> Unit,
    submit: () -> Unit,
) {
    val name = draft.to.trim()
    val toError = when {
        name.isEmpty() -> R.string.promises_sellers_promises_err_needs_to
        name.length > 120 -> R.string.promises_sellers_promises_err_to_too_long
        else -> null
    }
    val countError = if (!card.asksCount || draft.count.isBlank() || (draft.count.trim().toIntOrNull() ?: 0) >= 1) null
    else R.string.promises_sellers_promises_err_count
    val priceError = if (draft.price.isBlank() || draft.price == draft.shownPrice) null else {
        val plain = PlantFormUnits(danish = danish).inOwnMarks(draft.price)
        when {
            plain == null -> R.string.plant_form_err_not_number
            plain.startsWith('-') -> R.string.promises_sellers_promises_err_price
            else -> null
        }
    }
    val ready = toError == null && countError == null && priceError == null
    val shownTo = toError.takeIf { draft.tried }
    val shownCount = countError.takeIf { draft.tried }
    val shownPrice = priceError.takeIf { draft.tried }

    // Where Save goes when a box is wrong: the name, how many and the price
    val focus = remember { List(3) { FocusRequester() } }
    val places = remember { List(3) { BringIntoViewRequester() } }
    val scope = rememberCoroutineScope()

    FormSheet(close, changed = draft.changed, saving = busy) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text(stringResource(R.string.promises_sellers_promises_form_heading),
                Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)

            // To
            OutlinedTextField(
                value = draft.to,
                onValueChange = { if (!busy) change(draft.copy(to = it)) },
                Modifier.fillMaxWidth().bringIntoViewRequester(places[0]).focusRequester(focus[0]),
                label = { Text(stringResource(R.string.promises_sellers_promises_to)) },
                singleLine = true,
                enabled = !busy,
                isError = shownTo != null,
                supportingText = shownTo?.let { { Text(stringResource(it)) } },
                shape = ControlShape,
            )

            // How many, not on a plant
            if (card.asksCount) {
                OutlinedTextField(
                    value = draft.count,
                    onValueChange = { if (!busy) change(draft.copy(count = it)) },
                    Modifier.fillMaxWidth().bringIntoViewRequester(places[1]).focusRequester(focus[1]),
                    label = { Text(stringResource(R.string.promises_sellers_promises_how_many)) },
                    placeholder = { Text(stringResource(R.string.plant_page_optional)) },
                    singleLine = true,
                    enabled = !busy,
                    isError = shownCount != null,
                    supportingText = shownCount?.let { { Text(stringResource(it)) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = ControlShape,
                )
            }

            // Asking price, with its hint
            OutlinedTextField(
                value = draft.price,
                onValueChange = { if (!busy) change(draft.copy(price = it)) },
                Modifier.fillMaxWidth().bringIntoViewRequester(places[2]).focusRequester(focus[2]),
                label = { Text(stringResource(R.string.promises_sellers_promises_price)) },
                placeholder = { Text(stringResource(R.string.plant_page_optional)) },
                singleLine = true,
                enabled = !busy,
                isError = shownPrice != null,
                supportingText = shownPrice?.let { { Text(stringResource(it)) } },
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
                // It stays as it is stored until another one is picked
                if (draft.from != null && draft.from.state == null)
                    PickChip(promiseStateText(null), draft.state == null, { if (!busy) change(draft.copy(state = null)) }, enabled = !busy)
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

            val save = {
                if (ready) submit() else {
                    question.hide()
                    change(draft.copy(tried = true))
                    val wrong = listOf(toError, countError, priceError).indexOfFirst { it != null }
                    focus[wrong].requestFocus()
                    scope.launch { places[wrong].bringIntoView() }
                    Unit
                }
            }
            NewerVersion(question, promiseEditWords(danish), !busy, onBringBack = save, onLeave = close)

            Button(save,
                Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !busy, shape = ControlShape) {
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
    FormSheet(close, changed = paid, saving = busy) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text(stringResource(R.string.promises_sellers_promises_hand_over),
                Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)

            Text(stringResource(R.string.promises_sellers_promises_hand_over_question, row.promise.to.orEmpty()))

            // "They paid" only when there is a price
            row.price?.let { price ->
                SwitchRow(stringResource(R.string.promises_sellers_promises_they_paid, cardPrice(price, danish)), paid) {
                    if (!busy) setPaid(it)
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
    busy: Boolean,
    problem: PromiseProblem?,
    close: () -> Unit,
    submit: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        confirmButton = {
            TextButton(submit, enabled = !busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text(stringResource(R.string.plant_page_delete_yes))
            }
        },
        dismissButton = {
            TextButton(close, enabled = !busy) { Text(stringResource(R.string.cancel)) }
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
