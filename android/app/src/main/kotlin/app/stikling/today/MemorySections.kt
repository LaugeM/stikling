package app.stikling.today

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.Announced
import app.stikling.takesFocus
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.rooms.Message
import kotlin.coroutines.cancellation.CancellationException

private const val Listed = 5

internal fun LazyListScope.photoMemories(data: TodayLookBack?, actions: MemoryActions?) {
    data?.memory?.let { memory -> item(key = "memory") {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(memory.heading)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(memory.before, memory.after).forEach { picture ->
                    Column(Modifier.weight(1f)) {
                        MemoryPhoto(picture, Modifier.fillMaxWidth().aspectRatio(1f))
                        Text(picture.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (actions != null) {
                MemoryLink(memory.name) { actions.openPlant(memory.plantId) }
                OutlineButton(stringResource(R.string.memory_before_after), { actions.share(memory) }, enabled = actions.busy == null)
                ActionMessage(actions, MemoryButton.Share)
            } else Text(memory.name)
        }
    } }
    val anniversaries = data?.anniversaries.orEmpty()
    if (anniversaries.isNotEmpty()) item(key = "anniversaries") { AnniversaryRow(anniversaries, actions) }
    item(key = "anniversary-feedback") {
        Announced { if (actions?.completed == MemoryButton.Anniversaries) Text(stringResource(R.string.memory_dismissed)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnniversaryRow(plants: List<AnniversaryName>, actions: MemoryActions?) {
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        SectionTitle(if (plants.size == 1) stringResource(R.string.memory_anniversary_one, plants.single().name)
            else stringResource(R.string.memory_anniversary_other, plants.size))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            plants.take(Listed).forEachIndexed { index, plant ->
                val label = "${plant.name}, ${plant.years}"
                if (index > 0) Text("·", Modifier.clearAndSetSemantics {})
                if (actions == null) Text(label) else MemoryLink(label) { actions.openPlant(plant.window.plantId) }
            }
            if (plants.size > Listed) Text(stringResource(R.string.memory_more, plants.size - Listed),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        actions?.dismiss?.let { dismiss ->
            TextButton(onClick = { dismiss(plants.map { it.window }) }, enabled = actions.busy == null,
                modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.memory_dismiss)) }
            ActionMessage(actions, MemoryButton.Anniversaries)
        }
    }
}

internal fun LazyListScope.yearPromotion(year: YearPromotion?, actions: MemoryActions?, onYear: ((Int?) -> Unit)?) {
    if (onYear == null) return
    item(key = "year") {
        if (year == null || year.season == actions?.onlyOnDevice) Column(
            Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MemoryLink(stringResource(R.string.memory_so_far), focus = actions?.completed == MemoryButton.Year) { onYear(null) }
            if (year != null) Announced { Text(stringResource(R.string.memory_only_on_device)) }
        } else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(stringResource(R.string.memory_promo, year.season))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (actions != null) {
                    var image by remember(year, actions.revision) { mutableStateOf<ImageBitmap?>(null) }
                    LaunchedEffect(year, actions.revision) {
                        try { image = actions.thumbnail(year.artwork()) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { /* Figures beside the thumbnail are still available offline. */ }
                    }
                    val tile = Modifier.width(80.dp).aspectRatio(9f / 16)
                    image?.let { Image(it, contentDescription = null, modifier = tile) } ?: Spacer(tile)
                }
                Text(year.title.figures.joinToString(", ") { "${it.value} ${it.caption}" }, Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlineButton(stringResource(R.string.memory_see), { onYear(year.season) })
            if (actions != null) {
                val hide = actions.hide
                TextButton(onClick = { hide?.invoke(year.season) }, enabled = hide != null && actions.busy == null,
                    modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.memory_hide)) }
                ActionMessage(actions, MemoryButton.Year)
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
}

@Composable
private fun MemoryLink(text: String, focus: Boolean = false, click: () -> Unit) {
    val follow = if (focus) Modifier.takesFocus(true) else Modifier
    TextButton(onClick = click, modifier = Modifier.heightIn(min = 48.dp).then(follow)) { Text(text) }
}

@Composable
private fun ActionMessage(actions: MemoryActions, button: MemoryButton) {
    actions.error?.takeIf { it.first == button }?.let {
        Message(stringResource(it.second), error = true, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}
