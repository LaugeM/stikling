package app.stikling.today

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.stikling.OutlineButton
import app.stikling.R

internal enum class FirstCollectionLink(@StringRes val title: Int) {
    QuickAdd(R.string.r22_home_first_quick),
    Import(R.string.r22_home_first_import),
    Help(R.string.r22_home_first_help),
}

/** Three ways into an empty collection. Opening a destination does not add a record. */
@Composable
internal fun FirstCollectionLinks(open: (FirstCollectionLink) -> Unit) {
    for (link in FirstCollectionLink.entries) OutlineButton(
        onClick = { open(link) },
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.onPrimaryContainer,
    ) { Text(stringResource(link.title)) }
}
