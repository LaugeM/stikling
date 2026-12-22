package app.stikling.rooms

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.rooms.Room
import app.stikling.core.rooms.RoomPageView
import app.stikling.core.rooms.RoomReader
import app.stikling.core.storage.RecordStore
import app.stikling.today.SubjectNames
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone

private val PageWidth = 600.dp
private val RowGap = 10.dp

private sealed interface ListState {
    data object Loading : ListState
    data object Failed : ListState
    data class Ready(val rooms: List<Room>) : ListState
}

private sealed interface PageState {
    data object Loading : PageState
    data object Failed : PageState
    data class Ready(val id: String, val view: RoomPageView?) : PageState
}

/** The rooms and spots of the collection, read-only, under More. */
@Composable
internal fun RoomsScreen(
    collection: CollectionView,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    initialPlaceId: String? = null,
) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    RoomsScreen(
        collection,
        openStore = { app.records.open() },
        language = stringResource(R.string.today_language),
        onBack = onBack,
        modifier = modifier,
        initialPlaceId = initialPlaceId,
    )
}

@Composable
internal fun RoomsScreen(
    collection: CollectionView,
    openStore: suspend () -> RecordStore,
    language: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    initialPlaceId: String? = null,
) {
    val resources = LocalResources.current
    val names = remember(resources) { SubjectNames(resources) }
    // The open pages, the last one shown. Empty is the list of rooms.
    var stack by rememberSaveable(initialPlaceId) { mutableStateOf(listOfNotNull(initialPlaceId)) }
    var retry by remember { mutableIntStateOf(0) }
    val open = stack.lastOrNull()
    val popPage = {
        if (initialPlaceId != null && stack.size <= 1) onBack()
        else stack = stack.dropLast(1)
    }

    var listState by remember { mutableStateOf<ListState>(ListState.Loading) }
    LaunchedEffect(collection, retry, language) {
        listState = ListState.Loading
        listState = try {
            ListState.Ready(RoomReader(openStore(), collection.space, TimeZone.currentSystemDefault()).list(language))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ListState.Failed
        }
    }

    var pageState by remember { mutableStateOf<PageState>(PageState.Loading) }
    LaunchedEffect(collection, open, retry, language) {
        if (open == null) return@LaunchedEffect
        pageState = PageState.Loading
        pageState = try {
            PageState.Ready(open, RoomReader(openStore(), collection.space, TimeZone.currentSystemDefault()).page(open, language))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PageState.Failed
        }
    }

    BackHandler {
        if (stack.isNotEmpty()) popPage() else onBack()
    }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = PageWidth).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp),
        ) {
            if (open == null) {
                list(listState, onOpen = { stack = stack + it }, onRetry = { retry++ })
            } else {
                page(open, pageState, names, onBack = popPage, onOpen = { stack = stack + it }, onRetry = { retry++ })
            }
        }
    }
}

private fun LazyListScope.list(state: ListState, onOpen: (String) -> Unit, onRetry: () -> Unit) {
    item(key = "heading") {
        Text(
            stringResource(R.string.rooms_title),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
    when (state) {
        ListState.Loading -> item(key = "loading") { LoadingLine() }
        ListState.Failed -> item(key = "failed") { FailedLine(onRetry) }
        is ListState.Ready -> {
            if (state.rooms.isEmpty()) {
                item(key = "empty") {
                    Text(
                        stringResource(R.string.rooms_empty),
                        Modifier.padding(top = 16.dp),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                for (room in state.rooms) {
                    item(key = "room:${room.id}") {
                        PlaceRow(room.name, held(room.allPlants, room.allPropagations), onClick = { onOpen(room.id) })
                    }
                    for (spot in room.spots) {
                        item(key = "spot:${spot.id}") {
                            PlaceRow(spot.name, held(spot.plants, spot.propagations), onClick = { onOpen(spot.id) }, indented = true)
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.page(
    open: String,
    state: PageState,
    names: SubjectNames,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    onRetry: () -> Unit,
) {
    item(key = "back") {
        TextButton(onClick = onBack, contentPadding = ButtonDefaults.TextButtonContentPadding) {
            Text(stringResource(R.string.back))
        }
    }
    when {
        state is PageState.Ready && state.id == open && state.view == null ->
            item(key = "gone") {
                Text(
                    stringResource(R.string.rooms_gone),
                    Modifier.padding(top = 16.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        state is PageState.Ready && state.id == open -> pageReady(state.view!!, names, onOpen)
        state is PageState.Failed -> item(key = "failed") { FailedLine(onRetry) }
        else -> item(key = "loading") { LoadingLine() }
    }
}

private fun LazyListScope.pageReady(view: RoomPageView, names: SubjectNames, onOpen: (String) -> Unit) {
    item(key = "heading") {
        Text(
            view.name,
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
    // What stands in the place itself comes first, with no spot heading
    subjectRows("here", view, names, spotName = null, indented = false)
    // Then one row per spot, with what stands in it under the row
    for (spot in view.spots) {
        item(key = "spot:${spot.id}") {
            PlaceRow(spot.name, held(spot.plants, spot.propagations), onClick = { onOpen(spot.id) })
        }
        subjectRows("spot:${spot.id}", view, names, spotName = spot.name, indented = true)
    }
}

private fun LazyListScope.subjectRows(
    prefix: String,
    view: RoomPageView,
    names: SubjectNames,
    spotName: String?,
    indented: Boolean,
) {
    for (plant in view.plants) {
        if (plant.spotName != spotName) continue
        item(key = "$prefix:plant:${plant.plant.id}") {
            val name = names.plant(plant.plant)
            SubjectRow(name.text, name.italic, indented)
        }
    }
    for (propagation in view.propagations) {
        if (propagation.spotName != spotName) continue
        item(key = "$prefix:propagation:${propagation.propagation.id}") {
            val name = names.propagation(propagation.propagation)
            SubjectRow(name.text, name.italic, indented)
        }
    }
}

/** The List Row: the name and one meta line, on Surface with a hairline. Opens something. */
@Composable
private fun PlaceRow(name: String, meta: String, onClick: () -> Unit, indented: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth()
            .padding(start = if (indented) 24.dp else 0.dp, bottom = RowGap)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { }
            .heightIn(min = 48.dp)
            .padding(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                name,
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(meta, style = metaStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A plant or propagation on a page. Nothing opens from it. */
@Composable
private fun SubjectRow(name: String, italic: Boolean, indented: Boolean) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth()
            .padding(start = if (indented) 24.dp else 0.dp, bottom = RowGap)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, shape)
            .heightIn(min = 48.dp)
            .padding(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            name,
            style = if (italic) {
                // Bricolage has no italic, so a botanical name is set in the system font
                MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic, fontSize = 16.sp,
                )
            } else {
                MaterialTheme.typography.titleMedium
            },
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** "3 plants, 1 propagation", as the web writes the line under a room or spot. */
@Composable
private fun held(plants: Int, propagations: Int): String {
    val plantText = pluralStringResource(R.plurals.rooms_plants, plants, plants)
    val propagationText = pluralStringResource(R.plurals.rooms_propagations, propagations, propagations)
    return when {
        plants == 0 && propagations == 0 -> stringResource(R.string.rooms_empty_place)
        propagations == 0 -> plantText
        plants == 0 -> propagationText
        else -> stringResource(R.string.rooms_plants_and_propagations, plantText, propagationText)
    }
}

@Composable
private fun metaStyle() = MaterialTheme.typography.bodySmall.copy(
    fontSize = 13.sp,
    lineHeight = 18.sp,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun LoadingLine() {
    CircularProgressIndicator(Modifier.padding(top = 16.dp))
}

@Composable
private fun FailedLine(onRetry: () -> Unit) {
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.rooms_failed),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.error,
        )
        OutlinedButton(
            onClick = onRetry,
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
        ) {
            Text(stringResource(R.string.rooms_try_again))
        }
    }
}
