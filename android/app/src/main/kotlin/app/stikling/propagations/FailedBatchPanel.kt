package app.stikling.propagations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.careintervals.CareIntervalTexts
import app.stikling.core.propagations.FailedBatchComparison
import app.stikling.core.propagations.FailedBatchFact
import app.stikling.plants.historyLabels

/** Plain, wrapping observations under the failed batch's identity, including why a comparison is not shown. */
@Composable
internal fun FailedBatchPanel(comparison: FailedBatchComparison, text: PropagationText) {
    Surface(modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.failed_batch_title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium)
            Text(when {
                comparison.rooted < FailedBatchComparison.minimumRooted -> stringResource(R.string.failed_batch_too_few,
                    FailedBatchComparison.minimumRooted, comparison.rooted)
                comparison.facts.isEmpty() -> stringResource(R.string.failed_batch_nothing, comparison.rooted)
                else -> stringResource(R.string.failed_batch_compared, comparison.rooted)
            })
            val locale = LocalResources.current.configuration.locales[0]
            for (fact in comparison.facts) {
                Text(when (fact) {
                    is FailedBatchFact.Medium -> stringResource(R.string.failed_batch_medium,
                        text.medium(fact.here), fact.same, fact.count, text.medium(fact.most))
                    is FailedBatchFact.Aid -> stringResource(if (fact.usedHere) R.string.failed_batch_aid_used else R.string.failed_batch_aid_not_used,
                        stringResource(historyLabels.getValue("RootingAid.${fact.name}")), fact.rootedWith)
                    is FailedBatchFact.Month -> stringResource(R.string.failed_batch_month,
                        CareIntervalTexts.monthName(fact.here, locale), fact.around,
                        CareIntervalTexts.monthName((fact.here + 10) % 12 + 1, locale), CareIntervalTexts.monthName(fact.here % 12 + 1, locale),
                        fact.count, CareIntervalTexts.monthName(fact.most, locale))
                    is FailedBatchFact.Water -> fact.here?.let { here ->
                        stringResource(R.string.failed_batch_water, here, fact.usual, fact.compared)
                    } ?: stringResource(R.string.failed_batch_no_water, fact.compared, fact.usual)
                })
            }
        }
    }
}
