package app.stikling.tour

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.stikling.*
import app.stikling.R
import app.stikling.core.tour.TourClockException
import app.stikling.core.tour.TourRoute
import app.stikling.core.tour.TourStop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class TourControls(
    val stop: TourStop?, val route: TourRoute, val loading: Boolean, val failure: Int?, val imagesPending: Boolean,
    val showCollectionNotice: Boolean,
    val show: (TourStop?) -> Unit, val load: ((() -> Unit) -> Unit)?,
)

/** Only the route, step and collection identity can be restored. An outstanding read is never submitted again. */
@Composable
internal fun rememberTour(owner: ActiveRecords?, loaded: Boolean, open: (suspend (ActiveRecords) -> OpenedTour)?): TourControls {
    val space = owner?.takeIf { it.canEdit }?.space?.id
    var scopeId by rememberSaveable { mutableStateOf<String?>(null) }
    var route by rememberSaveable { mutableStateOf(TourRoute.Full) }
    var stop by rememberSaveable { mutableStateOf<TourStop?>(null) }
    LaunchedEffect(loaded, space) {
        if (loaded && scopeId != space) { stop = null; scopeId = null }
    }
    return key(owner) {
        var loading by remember { mutableStateOf(false) }
        var failure by remember { mutableStateOf<Int?>(null) }
        var pending by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        TourControls(stop.takeIf { space != null && space == scopeId }, route, loading, failure, pending, owner?.collectionId != null, { target ->
            scopeId = space
            stop = target
        }, if (owner == null || !owner.canEdit || open == null) null else { done ->
            if (!loading) {
                loading = true
                failure = null
                scope.launch {
                    try {
                        val opened = open(owner)
                        route = opened.route
                        pending = opened.imagesPending
                        done()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { failure = if (e is TourClockException) R.string.tour_clock else R.string.tour_failed }
                    finally { loading = false }
                }
            }
        })
    }
}

internal val LocalTourMark = compositionLocalOf<TourStop?> { null }

@Composable
internal fun Modifier.tourMark(at: TourStop): Modifier {
    if (LocalTourMark.current != at) return this
    val target = remember { BringIntoViewRequester() }
    LaunchedEffect(at) { withFrameNanos {}; target.bringIntoView() }
    return this.bringIntoViewRequester(target).border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small)
}

@Composable
internal fun StartTour(tour: TourControls, start: () -> Unit, settings: Boolean = false) {
    if (tour.load == null) return
    if (settings) app.stikling.settings.SettingsHeading(R.string.tour_about)
    if (!settings && tour.showCollectionNotice) {
        Text(stringResource(R.string.tour_collection_notice), color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
    if (settings && !tour.loading) HelpRow(R.string.tour_show, start,
        if (tour.showCollectionNotice) R.string.tour_collection_notice else R.string.tour_detail)
    else OutlineButton(onClick = start, enabled = !tour.loading, modifier = Modifier.fillMaxWidth(),
        color = if (settings) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onPrimaryContainer) {
        Text(stringResource(if (tour.loading) R.string.tour_loading else R.string.tour_show))
    }
    if (tour.failure != null) Text(stringResource(tour.failure),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
}

internal enum class TourLink(val title: Int) {
    Supplies(R.string.supplies_supplies_back_to_supplies), Search(R.string.search_open), Help(R.string.guides_help_help),
    Add(R.string.tour_add_plant), Import(R.string.tour_import),
}

@Composable
private fun MoreLinks(go: (TourLink) -> Unit) {
    val links = listOf(TourLink.Supplies, TourLink.Search, TourLink.Help)
    val labels = links.map { stringResource(it.title) }
    val more = stringResource(R.string.tour_more, *labels.toTypedArray())
    val styles = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    Text(buildAnnotatedString {
        append(more)
        links.forEachIndexed { index, link ->
            val start = more.indexOf(labels[index])
            if (start >= 0) addLink(LinkAnnotation.Clickable(link.name, styles) { go(link) }, start, start + labels[index].length)
        }
    })
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun TourCard(stop: TourStop, route: TourRoute, imagesPending: Boolean, go: (TourStop?) -> Unit, link: (TourLink) -> Unit, remove: (() -> Unit)? = null) {
    val index = route.stops.indexOf(stop)
    val (title, body) = when (stop) {
        TourStop.Today -> R.string.tour_today_title to R.string.tour_today_text
        TourStop.Plant -> R.string.tour_plant_title to R.string.tour_plant_text
        TourStop.Cutting -> R.string.tour_cutting_title to R.string.tour_cutting_text
        TourStop.Watering -> R.string.tour_watering_title to R.string.tour_watering_text
        TourStop.Data -> R.string.tour_data_title to R.string.tour_data_text
        TourStop.Closing -> R.string.tour_closing_title to null
    }
    val limit = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * .44f).toDp() }
    val region = stringResource(R.string.tour_region)
    Surface(Modifier.widthIn(max = 560.dp).fillMaxWidth().semantics { paneTitle = region },
        shape = MaterialTheme.shapes.medium, shadowElevation = 4.dp, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        key(stop) {
            Column(Modifier.heightIn(max = limit.coerceAtLeast(72.dp)).verticalScroll(rememberScrollState()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (body != null) Text(stringResource(R.string.tour_count, index + 1, route.stops.lastIndex), style = MaterialTheme.typography.labelLarge)
                Text(stringResource(title), Modifier.semantics { heading() }.takesFocus(true), style = MaterialTheme.typography.titleLarge)
                if (imagesPending) Text(stringResource(R.string.tour_images_pending))
                if (body != null) Text(stringResource(body))
                else {
                    MoreLinks(link)
                    if (remove != null) {
                        Text(stringResource(R.string.tour_keep))
                        OutlineButton(stringResource(R.string.tour_remove_it), remove)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { link(TourLink.Add) }) { Text(stringResource(R.string.tour_add_plant)) }
                        OutlineButton(stringResource(R.string.tour_import), { link(TourLink.Import) })
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    if (body != null) TextButton(onClick = { go(null) }) { Text(stringResource(R.string.tour_skip)) }
                    route.stops.getOrNull(index - 1)?.let { previous -> TextButton(onClick = { go(previous) }) { Text(stringResource(R.string.back)) } }
                    Button(onClick = { go(route.stops.getOrNull(index + 1)) }) { Text(stringResource(if (body != null) R.string.tour_next else R.string.tour_done)) }
                }
            }
        }
    }
}

/** Both buttons ask about the same collection. Switching owner closes the question. */
@Composable
internal fun rememberExampleRemoval(
    owner: ActiveRecords?, remove: (suspend (ActiveRecords) -> Unit)?, done: () -> Unit,
): (() -> Unit)? {
    if (owner == null || !owner.canEdit || remove == null) return null
    return key(owner) {
        var asking by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var failure by remember { mutableStateOf<Int?>(null) }
        val scope = rememberCoroutineScope()
        val dismiss = { if (!busy) { asking = false; failure = null } }
        if (asking) AlertDialog(
            onDismissRequest = dismiss,
            text = {
                Column {
                    Text(stringResource(R.string.tour_remove_confirm))
                    failure?.let { Text(stringResource(it),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton = { TextButton(onClick = dismiss, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    if (!busy) {
                        busy = true
                        failure = null
                        scope.launch {
                            try {
                                remove(owner)
                                asking = false
                                done()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                failure = if (e is TourClockException) R.string.tour_clock else R.string.tour_remove_failed
                            } finally {
                                busy = false
                            }
                        }
                    }
                }) { Text(stringResource(R.string.tour_remove), color = MaterialTheme.colorScheme.error) }
            },
        )
        val ask: () -> Unit = { asking = true }
        ask
    }
}
