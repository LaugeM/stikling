package app.stikling.dictionary

import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import app.stikling.CollectionView
import app.stikling.Loading
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.plants.Retry
import app.stikling.problems.BackButton
import app.stikling.problems.ErrorLine
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.rememberKeptListState

/** Where the names that come with the app are from, with the licence of each source. */
@Composable
internal fun PlantNamesScreen(app: StiklingApplication, view: CollectionView, backLabel: String, back: () -> Unit) {
    val read = rememberRead(app) { app.names.dictionary().sources }
    val uri = LocalUriHandler.current
    var failed by remember { mutableStateOf<String?>(null) }
    PageList("plant-names", rememberKeptListState(view.space.id, ready = read.value != null)) {
        item(key = "back") { BackButton(backLabel, back) }
        item(key = "title") { NameTitle(stringResource(R.string.plant_names_title), italic = false) }
        item(key = "hint") { Muted(stringResource(R.string.plant_names_hint)) }
        val sources = read.value
        if (sources == null) item(key = "wait") {
            if (read.failed) Retry(R.string.dictionary_could_not_load, read.retry) else Loading(Modifier.padding(16.dp))
        }
        // They are in the same file as the names, so there are none only when it couldn't be read
        else if (sources.isEmpty()) item(key = "failed") { Retry(R.string.dictionary_could_not_load, read.retry) }
        else items(sources) { source ->
            Panel {
                FactLink(source.version?.let { "${source.name} ($it)" } ?: source.name, stringResource(R.string.outside_open_in_browser)) {
                    failed = if (runCatching { uri.openUri(source.url) }.isFailure) source.url else null
                }
                if (failed == source.url) ErrorLine(stringResource(R.string.more_no_browser, source.url))
                Muted(stringResource(R.string.dictionary_source_line, source.covers, source.licence))
            }
        }
    }
}
