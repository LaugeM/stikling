package app.stikling.swap

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.compare.CompareCover
import app.stikling.core.model.PropagationType
import app.stikling.core.storage.RecordSpace
import app.stikling.core.swap.Offer
import app.stikling.core.swap.SwapRow
import app.stikling.problems.Body
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.propagations.PropagationText

/** As on the private swap list, the recipient and stage belong to the same link as the subject's name. */
@Composable
internal fun SwapSubjectRow(row: SwapRow, space: RecordSpace, words: PropagationText, open: () -> Unit) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = open)) {
        Panel {
            if (row.kind != Offer.Cutting) CompareCover(space, row.cover?.id, null, true, false)
            Text(row.listName, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            if (row.kind == Offer.Cutting) {
                Body(if (row.count == 0) stringResource(R.string.offer_swapallreserved)
                    else pluralStringResource(R.plurals.promises_sellers_promises_count_cuttings, row.count, row.count))
                Muted(words.stage(row.stage, row.type == PropagationType.Seed))
            } else row.subtitle?.let { Muted(it) }
            if (row.held.isNotEmpty()) Muted(stringResource(R.string.offer_swapreservedfor, row.held.joinToString { it.name }))
        }
    }
}
