package app.stikling.plants

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.R

/** One gesture recognizer: releasing a hold must never also open the profile. */
@Composable
internal fun PlantRowSurface(
    openPlant: () -> Unit, quickLabel: String?, openQuick: (() -> Unit)?, content: @Composable () -> Unit,
) {
    Surface(shape = MaterialTheme.shapes.medium, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).combinedClickable(
            onClick = openPlant, onLongClickLabel = quickLabel, onLongClick = openQuick,
        )) { content() }
    }
}

/** The same sheet from the visible button and a hold. Choosing an entry never saves it. */
@Composable
internal fun PlantRowQuickSheet(
    name: String, close: () -> Unit, water: () -> Unit, note: () -> Unit, openPlant: () -> Unit,
) {
    ListSheet(name, close) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            QuickChoice(R.string.list_water, water)
            QuickChoice(R.string.list_note, note)
            QuickChoice(R.string.plant_row_quick_open, openPlant)
        }
    }
}

@Composable
private fun QuickChoice(label: Int, choose: () -> Unit) {
    TextButton(choose, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(label), Modifier.fillMaxWidth())
    }
}
