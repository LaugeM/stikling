package app.stikling.compare

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import app.stikling.R
import app.stikling.problems.Muted
import app.stikling.problems.SecondaryButton

@Composable
internal fun Disclosure(label: String, open: Boolean, change: () -> Unit) {
    val state = stringResource(if (open) R.string.week_screen_expanded else R.string.week_screen_collapsed)
    SecondaryButton(label, true, change, Modifier.semantics { stateDescription = state })
}

/** The host already scrolls. Keep each section and its thumbnail requests bounded even when a
 * freshly pasted list of thousands of names starts expanded. No row is discarded. */
@Composable
internal fun <T> CompareRows(items: List<T>, row: @Composable (T) -> Unit) {
    val limit = 20
    var page by rememberSaveable { mutableIntStateOf(0) }
    val endPage = (items.size - 1).coerceAtLeast(0) / limit
    val here = page.coerceIn(0, endPage)
    val first = here * limit
    val after = (first + limit).coerceAtMost(items.size)
    if (endPage > 0) {
        Muted(stringResource(R.string.collection_compare_range, first + 1, after, items.size))
        SecondaryButton(stringResource(R.string.collection_compare_previous), here > 0, { page = here - 1 })
        SecondaryButton(stringResource(R.string.collection_compare_next), here < endPage, { page = here + 1 })
    }
    for (i in first until after) androidx.compose.runtime.key(i) { row(items[i]) }
}
