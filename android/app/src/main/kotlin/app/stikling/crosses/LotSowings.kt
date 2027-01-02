package app.stikling.crosses

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.crosses.BreedingLot
import app.stikling.core.crosses.sowingLinks
import app.stikling.core.crosses.cardFacts
import app.stikling.core.plants.PlantPicture
import app.stikling.plants.LocalPhoto
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.stikling.problems.Heading
import app.stikling.propagations.PropagationText

@Composable
internal fun BreedingUi.LotSowings(lot: BreedingLot, enabled: Boolean) {
    Heading(t("SowingsHeading"))
    val links = remember(p, lot) { p.sowingLinks(lot) }
    if (links.isEmpty()) {
        Text(t("SowingsEmpty"))
        return
    }
    val resources = LocalResources.current
    val words = remember(resources, w.language) { PropagationText(resources) }
    val commonNames = everydayNames()
    for ((link, raw) in links.zip(lot.sowings)) {
        val batch = link.child
        val facts = remember(p, raw, now, commonNames) { p.cardFacts(raw, now, commonNames) }
        val notes = cardNotes(facts)
        val label = listOfNotNull(
            link.number?.let { stringResource(R.string.prop_number, it) }, batch.name,
            t(batch.status), w.day(batch.day), notes.takeIf(String::isNotEmpty),
            if (facts.batch == null) stringResource(R.string.prop_propagation_summary,
                batch.count, words.typeName(link.type).lowercase(), words.medium(link.medium)) else null,
        ).joinToString(" · ")
        RecordRow(label, enabled, leading = batch.photo?.let { photo -> {
            LocalPhoto(app.media, p.space, PlantPicture(photo, null, null), batch.name, Modifier.size(52.dp), inRow = true)
        } }) { open(batch.href) }
    }
}
