package app.stikling.propagations

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.model.PlantStatus
import app.stikling.core.propagations.*
import app.stikling.plants.statusLabel

@Composable
internal fun BatchChildLink(child: BatchChild, finished: Boolean, openPlant: (String) -> Unit) {
    val state = when {
        finished && child.status == PlantStatus.Active -> child.room ?: stringResource(R.string.batch_in_collection)
        // The outcome names a gone plant's actual status; the active profile instead uses StatusOf.
        finished && child.status != null -> stringResource(statusLabel(child.status))
        finished -> child.statusWire ?: stringResource(R.string.plants_unknown_status)
        child.elsewhere && child.livesWith != null -> stringResource(R.string.st_history_status_lives_with, child.livesWith.orEmpty())
        child.elsewhere -> stringResource(R.string.st_history_status_not_yours)
        child.status == null -> child.statusWire ?: stringResource(R.string.plants_unknown_status)
        child.status == PlantStatus.Active && !child.pottedWith -> null
        else -> stringResource(statusLabel(child.status))
    }
    TextButton(onClick = { openPlant(child.id) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(listOfNotNull(child.name, state).joinToString(" · "))
    }
}

@Composable
internal fun BatchWaterDetails(facts: BatchWaterFacts, date: (kotlinx.datetime.LocalDate) -> String, edit: (() -> Unit)?) {
    Column {
        facts.watered?.let { Text(stringResource(R.string.prop_pair, stringResource(R.string.batch_watered), date(it))) }
        facts.changed?.let { Text(stringResource(R.string.prop_pair, stringResource(R.string.batch_water_changed), date(it))) }
        val interval = facts.interval
        if (interval != null || facts.offerReminder) {
            val value = if (interval == null) stringResource(R.string.batch_set_reminder)
                else pluralStringResource(R.plurals.batch_water_interval, interval, interval)
            val label = stringResource(R.string.prop_pair, stringResource(R.string.batch_water_reminder), value)
            if (edit == null) Text(label) else TextButton(onClick = edit, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(label) }
        }
    }
}

@Composable
internal fun BatchMilestones(batch: Batch, text: PropagationText, edit: ((CuttingProfileField) -> Unit)?) {
    Column {
        for (field in CuttingProfileField.entries) {
            val root = field == CuttingProfileField.Root
            if (root && batch.propagation.type == app.stikling.core.model.PropagationType.Seed) continue
            val date = if (root) batch.firstRoot else batch.firstLeaf
            if (date == null && !batch.propagation.isActive) continue
            val day = if (root) batch.firstRootDay else batch.firstLeafDay
            val name = stringResource(if (root) R.string.prop_first_root else R.string.prop_first_leaf)
            val value = when {
                date == null -> stringResource(R.string.cutting_milestone_not_yet)
                day == null -> text.date(date)
                else -> stringResource(R.string.cutting_milestone_day, text.date(date), day)
            }
            val label = stringResource(R.string.prop_pair, name, value)
            if (date != null && edit != null) LinkButton(label) { edit(field) } else Text(label)
        }
    }
}
