package app.stikling.propagations

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.PropagationType
import app.stikling.core.propagations.Batch
import app.stikling.core.propagations.FirstRootInterval
import app.stikling.core.propagations.PropagationList
import app.stikling.core.propagations.firstRootInterval
import app.stikling.core.propagations.readFirstRootSources
import app.stikling.guides.openInBrowser
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

@Composable
internal fun FirstRootIntervalLine(batches: PropagationList, row: Batch, text: PropagationText) {
    val context = LocalContext.current
    // A changed collection/list or selected batch must never display the previous batch's estimate, even while loading.
    val interval by key(batches, row.id) {
        produceState<FirstRootInterval?>(null) {
            value = withContext(Dispatchers.IO) {
                batches.firstRootInterval(row.id) {
                    try {
                        context.assets.open("first-roots.json").bufferedReader().use { readFirstRootSources(it.readText()) }
                    } catch (_: IOException) {
                        emptyList()
                    } catch (_: SerializationException) {
                        emptyList()
                    }
                }
            }
        }
    }
    when (val value = interval) {
        is FirstRootInterval.Experience -> {
            val days = if (value.first == value.last) stringResource(R.string.batch_roots_one_day, value.first)
                else stringResource(R.string.batch_roots_days, value.first, value.last)
            val stage = text.stage(PropagationStage.Rooted, row.propagation.type == PropagationType.Seed)
            val batchesText = stringResource(R.string.batch_roots_earlier, value.within, value.compared, stage)
            Text("$days. $batchesText", style = MaterialTheme.typography.bodyMedium)
            batches.pace(row)?.let { pace ->
                Text(stringResource(R.string.cutting_timing), style = MaterialTheme.typography.labelLarge)
                Text(stringResource(if (pace.slow) R.string.cutting_timing_slow else R.string.cutting_timing_on_time),
                    style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.cutting_timing_compared, pace.compared,
                    text.typeName(row.propagation.type).lowercase(), text.medium(row.propagation.medium),
                    stage.lowercase(), text.diary.days(pace.usualDays)), style = MaterialTheme.typography.bodyMedium)
            }
        }
        is FirstRootInterval.Published -> Column {
            Text(stringResource(R.string.batch_roots_published, value.first, value.last), style = MaterialTheme.typography.bodyMedium)
            if (value.differ) Text(stringResource(R.string.batch_roots_differ), style = MaterialTheme.typography.bodyMedium)
            value.sources.forEach { estimate ->
                TextButton(onClick = { openInBrowser(context, estimate.url) }) {
                    Text(stringResource(R.string.batch_roots_source, estimate.source))
                }
            }
        }
        null -> Unit
    }
}
