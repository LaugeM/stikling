package app.stikling.story

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.*
import app.stikling.R
import app.stikling.problems.BackButton
import app.stikling.problems.Muted
import app.stikling.problems.PrimaryButton
import app.stikling.core.storage.RecordStore
import app.stikling.core.settings.DateStyle
import app.stikling.core.sync.latestSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

internal data class StorySource(val store: RecordStore, val owner: ActiveRecords, val language: String, val zone: TimeZone)
private sealed interface Read<out T> {
    data object Loading : Read<Nothing>
    data object Missing : Read<Nothing>
    data object Failed : Read<Nothing>
    data class Data<T>(val data: T, val dates: StoryDates): Read<T>
}

/** Bind even cached offline reads to the active person, collection and record; never show the previous owner's data. */
@Composable
internal fun <T : Any> StoryHost(
    collection: CollectionView, id: String, missing: Int, onBack: (() -> Unit)?,
    pinned: Boolean = false, inline: Boolean = false,
    read: suspend (StorySource) -> T?, content: @Composable (T, ActiveRecords, StiklingApplication, StoryDates) -> Unit,
) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val owner = sync.active?.takeIf { it.space == collection.space }
    val language = stringResource(R.string.today_language)
    if (owner == null) {
        if (!inline) StoryNotice(stringResource(R.string.st_history_loading), onBack)
        return
    }
    key(owner.space.owner.name, owner.space.id, owner.person.id, id) {
        val scopeRead by rememberUpdatedState(read)
        var attempt by remember { mutableIntStateOf(0) }
        var state by remember { mutableStateOf<Read<T>>(Read.Loading) }
        LaunchedEffect(language, if (pinned) 0L else collection.revision, attempt) {
            try {
                val value = withContext(Dispatchers.IO) {
                    val store = app.records.open()
                    if (app.sync.state.value.active?.let { it.space == owner.space && it.person == owner.person } != true) return@withContext null
                    val zone = TimeZone.currentSystemDefault()
                    val data = scopeRead(StorySource(store, owner, language, zone)) ?: return@withContext null
                    // GrowthCurveLoader already reads the same setting as part of the plotted series.
                    val dates = if (inline) StoryDates(language, DateStyle.DayFirst) else
                        StoryDates.fromSettings(language, store.latestSettings(owner.person, zone)?.data)
                    Read.Data(data, dates)
                }
                state = value ?: Read.Missing
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state = Read.Failed
            }
        }
        when (val s = state) {
            Read.Loading -> if (!inline) StoryNotice(stringResource(R.string.st_history_loading), onBack)
            Read.Missing -> if (!inline) StoryNotice(stringResource(missing), onBack)
            Read.Failed -> Column(Modifier.fillMaxWidth().padding(16.dp)) {
                if (onBack != null) BackButton(stringResource(R.string.back), onBack)
                Muted(stringResource(R.string.st_history_load_failed))
                PrimaryButton(stringResource(R.string.ci_try_again), enabled = true, onClick = { attempt++ })
            }
            is Read.Data -> content(s.data, owner, app, s.dates)
        }
        Unit
    }
}

@Composable
private fun StoryNotice(message: String, onBack: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        if (onBack != null) BackButton(stringResource(R.string.back), onBack)
        Muted(message)
    }
}

/** The same reading width and gutters as ProblemWidgets.Page, without losing lazy rows. */
@Composable
internal fun StoryList(content: LazyListScope.() -> Unit) {
    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
internal fun StoryLink(text: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp),
        // A straight-ish edge and real side padding leave the first glyph visible even on tall, wrapped labels.
        shape = RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) { Text(text) }
}
