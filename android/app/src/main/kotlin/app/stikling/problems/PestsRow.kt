package app.stikling.problems

import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.core.problems.openCount
import app.stikling.core.storage.RecordStore
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** The row under More that opens the pests and problems, with how many are [open] when there are any. */
@Composable
internal fun PestsRow(open: Int, onOpen: () -> Unit) {
    ListItem(
        modifier = Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onOpen),
        trailingContent = if (open == 0) null else ({
            Text(pluralStringResource(R.plurals.problems_open_count, open, open), style = MaterialTheme.typography.bodyMedium)
        }),
    ) { Text(stringResource(R.string.problems_pests_title), style = MaterialTheme.typography.titleMedium) }
}

/** The row with the count of [collection], which is counted again when something in it changes. */
@Composable
internal fun PestsRow(collection: CollectionView?, records: suspend () -> RecordStore, onOpen: () -> Unit) {
    // Keep the count during a refresh, never while a different collection is being read.
    val open = remember(collection?.space) { mutableIntStateOf(0) }
    LaunchedEffect(open, collection?.revision) {
        if (collection != null) {
            open.intValue = try {
                withContext(Dispatchers.Default) { openCount(records(), collection.space, TimeZone.currentSystemDefault()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A message can quote a record; the page itself reports a read failure.
                Log.e("PestsRow", "Counting the open cases failed: ${e.javaClass.name}")
                0
            }
        }
    }
    PestsRow(open.intValue, onOpen)
}
