package app.stikling.today

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.today.GoodMonthKind

/** A hint, not a due task. Each kind opens its own filtered Plants list. */
@Composable
internal fun GoodMonthHint(lead: String, kinds: Map<GoodMonthKind, String>, open: ((GoodMonthKind) -> Unit)?) {
    val words = MaterialTheme.typography.bodyMedium
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val destination = stringResource(R.string.today_month_show_in_plants)
    FlowRow(
        modifier = Modifier.padding(bottom = 16.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(lead, style = words, color = muted)
        for ((kind, label) in kinds) {
            if (open == null) Text(label, style = words, color = muted)
            else {
                val hint = stringResource(R.string.today_month_spoken_hint, label)
                TextButton(
                    onClick = { open(kind) },
                    modifier = Modifier.heightIn(min = 48.dp).semantics {
                        contentDescription = hint
                        onClick(destination, null)
                    },
                    contentPadding = PaddingValues(horizontal = 4.dp),
                ) { Text(label, style = words, color = MaterialTheme.colorScheme.secondary, textDecoration = TextDecoration.Underline) }
            }
        }
    }
}
