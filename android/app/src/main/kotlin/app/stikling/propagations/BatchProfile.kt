package app.stikling.propagations

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.care.TimelineKind
import app.stikling.core.propagations.*

@Composable
internal fun BatchProfile(batch: Batch, history: BatchHistory, text: PropagationText, photos: LocalPhotos) {
    val latest = remember(history) { history.entries.firstOrNull { it.kind == TimelineKind.Note && it.text != null } }
    val otherEntries = remember(history) { history.entries.filterNot { it == latest } }
    val details = remember(batch, text) { text.details(batch) }
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (batch.cover != null) item { Gallery(batch, photos, text) }
        item { Identity(batch, text, Modifier.fillMaxWidth(), compact = false) }
        batch.notes?.let { item { Text(it) } }
        if (latest != null) item {
            Surface(shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                Entry(latest, text, Modifier.padding(14.dp))
            }
        }
        if (otherEntries.isNotEmpty() || latest == null) item { Section(R.string.prop_history) }
        if (history.entries.isEmpty()) item { Text(stringResource(R.string.prop_no_history)) }
        items(otherEntries, key = { it.id }) { entry ->
            Entry(entry, text, Modifier.fillMaxWidth())
            HorizontalDivider(Modifier.padding(top = 12.dp))
        }
        if (history.care.isNotEmpty()) {
            item { Section(R.string.prop_care) }
            items(history.care) { log ->
                Text(stringResource(R.string.prop_pair, text.date(log.day), text.care(log)))
            }
        }
        item { Section(R.string.prop_det_details) }
        items(details) { (label, value) ->
            Column {
                Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(value)
            }
        }
    }
}

@Composable
private fun Gallery(batch: Batch, photos: LocalPhotos, text: PropagationText) {
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val current = remember(batch, picked) { batch.photos.find { it.id == picked } ?: batch.cover } ?: return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        photos.Show(current, batch.displayName, Modifier.fillMaxWidth().heightIn(max = 320.dp).aspectRatio(1.6f))
        val caption = listOfNotNull(photos.day(current)?.let(text::date), current.description)
        if (caption.isNotEmpty()) Text(caption.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
        if (batch.photos.size > 1) {
            val label = stringResource(R.string.prop_photos)
            LazyRow(Modifier.semantics { contentDescription = label }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(batch.photos, key = { it.id }) { photo ->
                    val chosen = photo.id == current.id
                    val border = if (chosen) Modifier.border(2.dp, MaterialTheme.colorScheme.primary,
                        MaterialTheme.shapes.medium) else Modifier
                    photos.Show(photo, batch.displayName, Modifier.size(68.dp).then(border)
                        .selectable(chosen, role = Role.Button, onClick = { picked = photo.id }).padding(4.dp),
                        thumbnail = true)
                }
            }
        }
    }
}

@Composable
private fun Section(label: Int) {
    Text(stringResource(label), Modifier.padding(top = 12.dp).semantics { heading() },
        style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun Entry(entry: BatchEntry, text: PropagationText, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(listOfNotNull(entry.day?.let(text::date), text.title(entry)).joinToString(" · "),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
        text.body(entry)?.let { Text(it) }
    }
}
