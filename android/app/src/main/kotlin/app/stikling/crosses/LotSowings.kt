package app.stikling.crosses

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.crosses.BreedingLot
import app.stikling.core.crosses.sowingLinks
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
    for (link in links) {
        val batch = link.child
        val label = listOfNotNull(
            link.number?.let { stringResource(R.string.prop_number, it) }, batch.name, link.botanical,
            t(batch.status), w.day(batch.day), stringResource(R.string.prop_propagation_summary,
                batch.count, words.typeName(link.type).lowercase(), words.medium(link.medium)),
            batch.left?.takeUnless { batch.status == "StageDone" || batch.status == "StageFailed" }
                ?.let { stringResource(R.string.prop_card_left, it) },
        ).joinToString(" · ")
        RecordRow(label, enabled = enabled) { open(batch.href) }
    }
}
