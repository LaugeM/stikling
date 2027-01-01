package app.stikling.plants

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.plants.*
import app.stikling.dictionary.LetterNavigation
import kotlinx.coroutines.launch

@Composable
internal fun PlantListJump(sections: PlantListSections, grid: LazyGridState) {
    val scope = rememberCoroutineScope()
    val targets = remember(sections) { PlantListSections.letters.map { it to sections.letterTargets[it] } }
    // The grid ends with exactly these lines; header, filters and links above can appear or disappear.
    LetterNavigation(targets) { at ->
        scope.launch {
            val first = grid.layoutInfo.totalItemsCount - sections.lines.size
            if (first >= 0) grid.scrollToItem(first + at)
        }
    }
}

@Composable
internal fun PlantSectionHeading(line: PlantListLine.Heading, sort: PlantSort) {
    val title = line.name ?: stringResource(if (sort == PlantSort.Genus) R.string.plantlist_extra_nogenus else R.string.plantlist_extra_noroom)
    FlowRow(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { heading() },
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium,
            fontStyle = FontStyle.Italic.takeIf { sort == PlantSort.Genus && line.name != null })
        Text(line.count.toString(), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun plantCount(n: Int) = pluralStringResource(R.plurals.today_plants, n, n.toString())

@Composable
internal fun SpareBatchSheet(count: Int, busy: Boolean, problem: SaveProblem?, close: () -> Unit, save: (String?) -> Unit) {
    ListSheet(stringResource(R.string.plantlist_extra_offerforswap, plantCount(count)), close, busy) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            for ((mark, label) in listOf("CuttingsToSpare" to R.string.plantlist_extra_cuttingstospare,
                "UpForSwap" to R.string.plantlist_extra_upforswap, null to R.string.plantlist_extra_notoffered)) {
                TextButton(onClick = { save(mark) }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(label))
                }
            }
            if (problem != null) ProblemLine(stringResource(R.string.list_failed))
        }
    }
}

@Composable
internal fun batchResultText(result: BatchResult): String {
    val s = result.spare ?: return stringResource(R.string.list_savedcount, result.changed)
    val mark = stringResource(when (s.mark) {
        "CuttingsToSpare" -> R.string.plantlist_extra_cuttingstospare
        "UpForSwap" -> R.string.plantlist_extra_upforswap
        else -> R.string.plantlist_extra_marknotoffered
    }).lowercase()
    return when {
        s.already == 0 -> stringResource(R.string.plantlist_extra_marked, plantCount(s.changed), mark)
        s.changed == 0 -> pluralStringResource(R.plurals.plantlist_extra_alreadymarked, s.already, plantCount(s.already), mark)
        else -> pluralStringResource(R.plurals.plantlist_extra_markedsome, s.already, plantCount(s.changed), mark, plantCount(s.already))
    }
}
