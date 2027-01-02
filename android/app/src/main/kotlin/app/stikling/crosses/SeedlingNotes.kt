package app.stikling.crosses

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.crosses.SeedlingCardFacts
import app.stikling.core.names.EverydayNameBook
import app.stikling.propagations.PropagationText

@Composable
internal fun BreedingUi.everydayNames(): EverydayNameBook? {
    val book by produceState<EverydayNameBook?>(null, app, w.language) {
        value = app.names.everyday(w.language)
    }
    return book
}

@Composable
internal fun BreedingUi.cardNotes(facts: SeedlingCardFacts): String {
    val resources = LocalResources.current
    val words = remember(resources, w.language) { PropagationText(resources) }
    return listOfNotNull(
        facts.subtitle,
        facts.batch?.let { batch ->
            val days = batch.days?.takeIf { batch.propagation.isActive }
            listOfNotNull(words.summary(batch), days?.let { w.get("AgeDays", it, listOf(it.toString())) }).joinToString(" · ")
        },
        if (facts.favourite) stringResource(R.string.plants_favourite) else null,
        if (facts.quarantine) stringResource(R.string.plants_quarantine) else null,
        if (facts.dormant) stringResource(R.string.plants_dormant) else null,
        facts.spare?.let { stringResource(if (it == "CuttingsToSpare") R.string.plant_form_swap_cuttings else R.string.plant_form_swap_plant) },
    ).joinToString(" · ")
}
