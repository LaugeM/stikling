package app.stikling.crosses

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.crosses.BreedingChildCard
import app.stikling.core.plantform.PlantFormChecks
import app.stikling.core.plants.PlantPicture
import app.stikling.plants.LocalPhoto
import app.stikling.problems.Muted
import app.stikling.problems.Panel

@Composable
internal fun BreedingUi.SeedlingCard(card: BreedingChildCard, picking: Boolean, picked: Boolean, notes: String, action: () -> Unit) {
    val tap = if (picking) Modifier.toggleable(picked, role = Role.Checkbox, onValueChange = { action() })
        else Modifier.clickable(role = Role.Button, onClick = action)
    Panel {
        Row(Modifier.fillMaxWidth().then(tap).heightIn(min = 48.dp).padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            LocalPhoto(app.media, p.space, card.photo?.let { PlantPicture(it, null, null) }, card.name, Modifier.size(52.dp), inRow = true)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                card.number?.let { PlantFormChecks.number(it) }?.let { Muted(stringResource(R.string.prop_number, it)) }
                Text(card.name)
                Muted(t(card.status, card.owner))
                if (notes.isNotBlank()) Muted(notes)
                w.day(card.day)?.let { Muted(it) }
                Muted(stringResource(if (card.batch) R.string.prop_det_count_started else R.string.st_history_card_in_pot, card.count))
                card.left?.let { Muted(stringResource(R.string.prop_card_left, it)) }
            }
            if (picking) Checkbox(picked, onCheckedChange = null)
        }
    }
}
