package app.stikling.labels

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.StiklingApplication

/**
 * The route of the page that makes labels for picked rows: comma-delimited ids of one kind,
 * the way [LabelsPage] takes them. The other kind is left out.
 */
internal fun labelsPage(plants: String? = null, cuttings: String? = null): String =
    "labels:" + if (plants != null) "plants=$plants" else "cuttings=${cuttings.orEmpty()}"

/** Reads the plants and cuttings ids back out of a [labelsPage] route. */
internal fun labelRouteIds(page: String): Pair<String?, String?> {
    val ids = page.substringAfter(':')
    return if (ids.startsWith("plants=")) ids.removePrefix("plants=") to null
    else null to ids.removePrefix("cuttings=")
}

/**
 * [LabelsPage] as a page of its own, so Back and a turn of the phone keep what was under it.
 * Waits for the open collection to be the one the page was opened from, and closes on Back
 * or on the page's own button, which names the list it came from.
 */
@Composable
internal fun LabelSelectionHost(view: CollectionView, plants: String?, cuttings: String?,
                                fromPlants: MutableState<List<String>?>? = null, close: () -> Unit) {
    if (plants == null && cuttings == null && fromPlants?.value == null) return
    val app = LocalContext.current.applicationContext as StiklingApplication
    val status by app.sync.state.collectAsStateWithLifecycle()
    // For a moment after a change of collection the open one and the page's can differ
    if (status.active?.space != view.space) {
        Text(stringResource(R.string.loading), Modifier.padding(32.dp))
        return
    }
    BackHandler(onBack = close)
    LabelsPage(plants, cuttings, fromPlants) { close() }
}

/** The bar under a list while rows are picked: how many, and the way to their labels. */
@Composable
internal fun LabelSelectionBar(count: Int, selectAllShown: () -> Unit, clear: () -> Unit, labels: () -> Unit, canSelectAll: Boolean = true, canOpenLabels: Boolean = count > 0) {
    Surface(tonalElevation = 3.dp) {
        // FlowRow, so the buttons drop to their own lines when large text leaves no room beside them
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            // Said when the number changes
            Text(
                pluralStringResource(R.plurals.label_selection_selected, count, count),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            TextButton(onClick = selectAllShown, modifier = Modifier.heightIn(min = 48.dp), enabled = canSelectAll) {
                Text(stringResource(R.string.label_selection_select_all))
            }
            if (count > 0) TextButton(onClick = clear, Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.label_selection_clear))
            }
            Button(onClick = labels, enabled = canOpenLabels, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.labels_title))
            }
        }
    }
}
