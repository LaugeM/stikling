package app.stikling.share

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.names.EverydayNameBook
import app.stikling.plantform.SwitchRow
import app.stikling.rooms.Hint
import app.stikling.rooms.MainButton

/**
 * The share sheet: what to include, a preview of the text, and a button that opens Android's share dialog.
 * [selected] is true when the person picked plants; otherwise the visible rows are shared.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlantListShareSheet(
    plants: List<SharePlant>,
    selected: Boolean,
    everyday: EverydayNameBook?,
    language: String,
    onDismiss: () -> Unit,
) {
    var nicknames by rememberSaveable { mutableStateOf(false) }
    var footer by rememberSaveable { mutableStateOf(true) }
    var failed by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val resources = context.resources

    val labels = remember(resources) {
        PlantShareLabels(
            unnamedPlant = resources.getString(R.string.plant_list_share_unnamed_plant),
            markCuttings = resources.getString(R.string.plant_list_share_mark_cuttings),
            markUpForSwap = resources.getString(R.string.plant_list_share_mark_up_for_swap),
            footer = resources.getString(R.string.plant_list_share_kept_in_stikling),
        )
    }
    val count = pluralStringResource(R.plurals.today_plants, plants.size, plants.size.toString())
    val text = remember(plants, everyday, labels, nicknames, footer, language) {
        PlantListText.build(
            plants,
            everyday = { g, s, c -> everyday?.of(g, s, c) },
            labels = labels,
            options = PlantShareOptions(nicknames, footer),
            language = language,
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.plant_list_share_as_text),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            Hint(stringResource(
                if (selected) R.string.plant_list_share_selected else R.string.plant_list_share_shown,
                count,
            ))
            SwitchRow(stringResource(R.string.plant_list_share_nicknames), nicknames) { nicknames = it }
            SwitchRow(stringResource(R.string.plant_list_share_footer,
                stringResource(R.string.plant_list_share_kept_in_stikling)), footer) { footer = it }
            Text(stringResource(R.string.plant_list_share_preview),
                Modifier.padding(top = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.titleMedium)
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
            }
            if (failed) {
                Text(stringResource(R.string.plant_list_share_failed),
                    color = MaterialTheme.colorScheme.error)
            }
            MainButton(stringResource(R.string.plant_list_share_button), {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                try {
                    context.startActivity(Intent.createChooser(send, null))
                    failed = false
                } catch (_: RuntimeException) {
                    failed = true
                }
            }, enabled = plants.isNotEmpty())
        }
    }
}
