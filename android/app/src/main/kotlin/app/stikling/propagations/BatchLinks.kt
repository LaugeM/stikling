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
    if (batch.spareAvailable > 0) LinkButton(stringResource(R.string.prop_card_to_swap, batch.spareAvailable)) {
        actions.openPage("swap:")
    }
    if (batch.propagation.isActive) return
    Text(stringResource(R.string.cutting_outcome_heading), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.prop_pair, stringResource(R.string.prop_tl_kind_potted_up),
        stringResource(R.string.cutting_outcome_potted, batch.propagation.pottedUpCount, batch.propagation.startedCount)))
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
        val setup = facts.setup
        setup.splitFromName?.let { name -> setup.splitFromId?.let { id ->
            LinkButton(stringResource(R.string.cutting_split_from, name)) { actions.openPage("propagation:$id") }
        } }
        when {
            mother != null && parentId != null -> {
                if (!batch.probably) label(R.string.batch_taken_from)
                val name = if (batch.probably) stringResource(R.string.prop_probably, mother) else mother
                LinkButton(name) { actions.openPlant(parentId) }
            }
            seller != null -> {
                label(R.string.prop_source)
                LinkButton(seller.name) { actions.openPage("batch-seller:${seller.id}") }
                text.poorArrival(setup)?.let { Text(it) }
                setup.arrivalNote?.let { Text(it) }
            }
            else -> {
                label(R.string.prop_source)
                Text(batch.source ?: stringResource(R.string.cutting_setup_no_parent))
            }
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
        } else {
            label(R.string.prop_place)
            Text(stringResource(R.string.cutting_setup_no_location))
        }
        setup.container?.let { label(R.string.prop_container); Text(it) }
        setup.mix?.let { mix ->
            Text(stringResource(if (mix.retired) R.string.cutting_setup_retired_mix else R.string.cutting_setup_mix, mix.name))
            if (mix.recipe.isNotBlank()) Text(mix.recipe)
            setup.mixedOn?.let { Text(stringResource(R.string.cutting_setup_batch, text.date(it))) }
        }
        if (setup.rootingAids.isNotEmpty()) { label(R.string.batch_form_aids); Text(text.aids(setup.rootingAids)) }
        if (setup.traits.isNotEmpty()) { label(R.string.plant_form_traits); Text(setup.traits.joinToString(" · ")) }
    }
}
