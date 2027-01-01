package app.stikling.propagations

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.model.PropagationType
import app.stikling.core.propagations.Batch
import app.stikling.core.propagations.BatchProfileFacts
import app.stikling.core.propagations.duration
import app.stikling.plants.standingReading
import app.stikling.rooms.windowsLine
import app.stikling.settings.LocalUnits

@Composable
internal fun BatchOutcome(batch: Batch, facts: BatchProfileFacts, actions: ProfileActions) {
    for (other in facts.clashes) {
        LinkButton(stringResource(R.string.plant_form_clash_one, other.name, batch.number.orEmpty())) {
            if (other.isPropagation) actions.openPage("propagation:${other.id}") else actions.openPlant(other.id)
        }
    }
    val duration = batch.duration() ?: return
    duration.days?.let { Text(pluralStringResource(R.plurals.batch_ran_for, it, it)) }
    duration.firstSign?.let {
        Text(stringResource(if (batch.propagation.type == PropagationType.Seed) R.string.batch_first_seedling_day
            else R.string.prop_first_root_on_day, it.toString()))
    }
}

@Composable
internal fun BatchLinks(batch: Batch, facts: BatchProfileFacts, text: PropagationText, actions: ProfileActions) {
    @Composable fun label(id: Int) = Text(stringResource(id), style = MaterialTheme.typography.labelLarge)
    Column {
        val mother = batch.parentPlant
        val parentId = batch.parentId
        val seller = facts.seller
        when {
            mother != null && parentId != null -> {
                if (!batch.probably) label(R.string.batch_taken_from)
                val name = if (batch.probably) stringResource(R.string.prop_probably, mother) else mother
                LinkButton(name) { actions.openPlant(parentId) }
            }
            seller != null -> {
                label(R.string.prop_source)
                LinkButton(seller.name) { actions.openPage("batch-seller:${seller.id}") }
            }
            else -> batch.source?.let { label(R.string.prop_source); Text(it) }
        }
        batch.experiment?.let {
            label(R.string.prop_experiment)
            LinkButton(it) { actions.openPage("results:") }
        }
        val place = batch.place
        val id = batch.standingId
        if (place != null && id != null) {
            label(R.string.prop_place)
            LinkButton(place) { actions.openPage("room:$id") }
            val units = LocalUnits.current.copy(danish = stringResource(R.string.today_language) == "da")
            val reading = facts.conditions?.let { standingReading(it, units, text.diary, LocalResources.current) }
            val windows = facts.windows.takeIf { it.isNotEmpty() }?.let { windowsLine(it) }
            val line = listOfNotNull(reading, windows).joinToString(" · ")
            if (line.isNotEmpty()) LinkButton(line) { actions.openPage("room:$id") }
        }
    }
}
