package app.stikling.wishes

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.wishes.WishEntry
import app.stikling.core.wishes.WishNames
import app.stikling.core.wishes.WishShareLabels
import app.stikling.core.wishes.WishShareOptions
import app.stikling.core.wishes.WishScreenRules
import app.stikling.rooms.Hint
import app.stikling.rooms.MainButton

/** The share sheet: what to include, a preview of the text, and a button that opens Android's share dialog. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WishShareSheet(
    wishes: List<WishEntry>,
    language: String,
    resources: android.content.res.Resources,
    onDismiss: () -> Unit,
) {
    var notes by rememberSaveable { mutableStateOf(false) }
    var price by rememberSaveable { mutableStateOf(false) }
    var priority by rememberSaveable { mutableStateOf(false) }
    var app by rememberSaveable { mutableStateOf(true) }
    var failed by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    val labels = remember(resources) {
        WishShareLabels(
            heading = resources.getString(R.string.wishes_wishlist_text_heading),
            mustHave = resources.getString(R.string.wishes_wishlist_text_must_have),
            maybe = resources.getString(R.string.wishes_wishlist_text_maybe),
            appLine = resources.getString(R.string.wishes_kept_in_stikling),
            amount = { resources.getString(R.string.wishes_wishlist_text_would_pay, it) },
        )
    }
    val text = remember(wishes, language, labels, notes, price, priority, app) {
        WishScreenRules.share(wishes, language, labels,
            WishShareOptions(notes, price, app, priority), WishNames.None)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.wishes_wishlist_share_as_text),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            Hint(stringResource(R.string.wishes_wishlist_share_hint))
            ShareSwitch(
                // The text for this switch is missing from wishes.xml; the coordinator adds it.
                label = "Notes",
                checked = notes, onCheckedChange = { notes = it })
            ShareSwitch(
                label = stringResource(R.string.wishes_wishlist_share_price),
                checked = price, onCheckedChange = { price = it })
            ShareSwitch(
                label = stringResource(R.string.wishes_wishlist_share_priority),
                checked = priority, onCheckedChange = { priority = it })
            ShareSwitch(
                label = stringResource(R.string.wishes_wishlist_share_app,
                    stringResource(R.string.wishes_kept_in_stikling)),
                checked = app, onCheckedChange = { app = it })
            Text(stringResource(R.string.wishes_wishlist_share_preview),
                Modifier.padding(top = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.titleMedium)
            SurfacePreview(text)
            if (failed) {
                Text(stringResource(R.string.wishes_share_failed),
                    color = MaterialTheme.colorScheme.error)
            }
            MainButton(stringResource(R.string.wishes_share_button), {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                try {
                    context.startActivity(Intent.createChooser(send, null))
                    failed = false
                } catch (_: ActivityNotFoundException) {
                    failed = true
                }
            })
        }
    }
}

@Composable
private fun ShareSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked, onCheckedChange)
    }
}

@Composable
private fun SurfacePreview(text: String) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace)
    }
}
