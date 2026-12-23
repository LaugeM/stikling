package app.stikling.propagations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.model.PropagationType
import app.stikling.core.propagations.BatchEndRules
import app.stikling.core.propagations.BatchEndSheetData
import app.stikling.core.propagations.BatchUnitAction
import app.stikling.core.propagations.OutcomeFailure
import app.stikling.plants.ControlShape

/** The three ways a batch can end, as the web's stage sheet asks them. What is typed stays in [input]. */
@Composable
internal fun EndSheet(
    model: PropagationActionsViewModel, open: SheetState, input: EndInput, data: BatchEndSheetData,
    text: PropagationText,
) {
    Title(stringResource(when (input.action) {
        BatchUnitAction.Failed -> R.string.batch_end_propagations_det_mark_failed
        BatchUnitAction.GiveAway -> if (data.batch.remainingCount == 1)
            R.string.batch_end_propagations_det_gave_it
        else R.string.batch_end_propagations_det_gave_some
        BatchUnitAction.Split -> R.string.batch_end_propagations_det_move_some
    }))
    Problem(model, open)
    when (input.action) {
        BatchUnitAction.Failed -> FailedForm(model, input, data, text)
        BatchUnitAction.GiveAway -> GaveAwayForm(model, input, data, text)
        BatchUnitAction.Split -> SplitForm(model, input, data, text)
    }
}

@Composable
private fun FailedForm(
    model: PropagationActionsViewModel, input: EndInput, data: BatchEndSheetData, text: PropagationText,
) {
    val count = input.countOrNull()
    Hint(stringResource(R.string.batch_end_propagations_det_failed_hint),
        count != null && data.finishes(count))
    if (data.showUnitCount) {
        CountField(input, pluralStringResource(R.plurals.batch_end_propagations_det_how_many_left,
            data.batch.remainingCount, data.batch.remainingCount),
            count == null || !data.countIsValid(count))
    }
    Text(optional(stringResource(R.string.batch_end_propagations_det_why)),
        style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (reason in data.failureReasons) {
            Chip(input.reason == reason, stringResource(reason.label()), enabled = !model.busy) {
                input.reason = BatchEndRules.pickedReason(input.reason, reason)
            }
        }
    }
    OutlinedTextField(
        input.note, { input.note = it }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(optional(stringResource(R.string.prop_tl_kind_note))) },
        placeholder = { Text(stringResource(R.string.batch_end_propagations_det_failed_note_placeholder)) },
    )
    DateField(stringResource(R.string.act_date), input.day, data.dateMin, data.dateMax, text) { input.day = it }
    val n = count ?: 1
    SaveBack(model, input, data, pluralStringResource(R.plurals.batch_end_mark_failed, n, n))
}

@Composable
private fun GaveAwayForm(
    model: PropagationActionsViewModel, input: EndInput, data: BatchEndSheetData, text: PropagationText,
) {
    val count = input.countOrNull()
    Hint(stringResource(R.string.batch_end_propagations_det_gave_hint),
        count != null && data.finishes(count))
    if (data.showUnitCount) {
        CountField(input, pluralStringResource(R.plurals.batch_end_propagations_det_how_many_left,
            data.batch.remainingCount, data.batch.remainingCount),
            count == null || !data.countIsValid(count))
    }
    OutlinedTextField(
        input.recipient, { input.recipient = it }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(optional(stringResource(R.string.batch_end_propagations_det_who_got))) },
    )
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = input.sold, enabled = !model.busy, role = Role.Checkbox) { input.sold = it },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(checked = input.sold, onCheckedChange = null)
        Text(stringResource(R.string.batch_end_propagations_det_sold))
    }
    if (input.sold) {
        OutlinedTextField(
            input.price, { input.price = it }, Modifier.fillMaxWidth(), singleLine = true,
            isError = !BatchEndRules.priceIsValid(true, input.priceOrNull()),
            label = { Text(optional(stringResource(R.string.batch_end_propagations_det_sold_price))) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
        Text(stringResource(R.string.batch_end_propagations_det_sold_price_hint),
            style = MaterialTheme.typography.bodyMedium)
    }
    DateField(stringResource(R.string.act_date), input.day, data.dateMin, data.dateMax, text) { input.day = it }
    val n = count ?: 1
    SaveBack(model, input, data, pluralStringResource(R.plurals.batch_end_mark_given, n, n))
}

@Composable
private fun SplitForm(
    model: PropagationActionsViewModel, input: EndInput, data: BatchEndSheetData, text: PropagationText,
) {
    val count = input.countOrNull()
    Text(stringResource(R.string.batch_end_propagations_det_split_hint),
        style = MaterialTheme.typography.bodyMedium)
    if (data.showSplitCount) {
        CountField(input, pluralStringResource(R.plurals.batch_end_propagations_det_split_how_many,
            data.maxSplit, data.maxSplit),
            count == null || !data.splitCountIsValid(count))
    }
    Text(stringResource(R.string.batch_end_propagations_det_split_stage),
        style = MaterialTheme.typography.labelLarge)
    val seed = data.batch.type == PropagationType.Seed
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (stage in data.splitStages) {
            Chip(input.stage == stage, text.stage(stage, seed), enabled = !model.busy) {
                input.stage = stage
            }
        }
    }
    DateField(stringResource(R.string.act_date), input.day, data.dateMin, data.dateMax, text) { input.day = it }
    val n = count ?: 1
    SaveBack(model, input, data, pluralStringResource(R.plurals.batch_end_split_amount, n, n))
}

@Composable
private fun Hint(hint: String, finishes: Boolean) {
    Text(if (finishes) "$hint ${stringResource(R.string.batch_end_propagations_det_finishes)}" else hint,
        style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun CountField(input: EndInput, label: String, isError: Boolean) {
    OutlinedTextField(
        input.count, { input.count = it }, Modifier.fillMaxWidth(), singleLine = true, isError = isError,
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

@Composable
private fun SaveBack(model: PropagationActionsViewModel, input: EndInput, data: BatchEndSheetData, label: String) {
    val count = input.countOrNull()
    Actions {
        Button(
            shape = ControlShape,
            onClick = model::saveEnd,
            enabled = count != null && data.dateFits(input.day) &&
                data.unitSaveEnabled(input.action, count, model.busy, input.sold, input.priceOrNull()),
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(label) }
        TextButton(
            onClick = model::backFromEnd, enabled = !model.busy,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.back)) }
    }
}

@Composable
private fun optional(label: String) = "$label ${stringResource(R.string.batch_end_propagations_det_optional)}"

private fun OutcomeFailure.label() = when (this) {
    OutcomeFailure.Rotted -> R.string.batch_end_propagations_chip_rotted
    OutcomeFailure.DriedOut -> R.string.batch_end_propagations_chip_dried_out
    OutcomeFailure.Pests -> R.string.batch_end_propagations_chip_pests
    OutcomeFailure.Mould -> R.string.batch_end_propagations_chip_mould
    OutcomeFailure.NeverRooted -> R.string.batch_end_propagations_chip_never_rooted
    OutcomeFailure.DontKnow -> R.string.batch_end_propagations_chip_unknown
}
