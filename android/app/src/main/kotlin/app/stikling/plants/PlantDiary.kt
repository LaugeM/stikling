package app.stikling.plants

import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.stikling.R
import app.stikling.core.shelves.ShelfHistoryRow
import app.stikling.core.shelves.mergeShelfHistory
import app.stikling.shelves.HistoryShelfRow
import app.stikling.displayFormats
import app.stikling.core.settings.DateStyle
import app.stikling.largeText
import app.stikling.core.plants.*
import app.stikling.mentions.LinkedNote
import app.stikling.measures.measureLine
import kotlinx.datetime.LocalDate

/** What an entry in the diary can ask for. */
internal class DiaryActions(
    val openPhoto: (String) -> Unit, val correct: (DiaryEntry) -> Unit, val delete: (DiaryEntry) -> Unit,
    val openLink: (DiaryLink) -> Unit, val selected: HistoryHit? = null, val openShelf: (String) -> Unit = {},
)

/** The diary, newest day first. Only the days on screen are laid out, so years of it cost nothing to open. */
internal fun LazyListScope.diary(
    page: PlantPage, today: LocalDate, text: DiaryText, name: String, photos: PagePhotos, actions: DiaryActions, canLog: Boolean,
) {
    if (page.unreadable > 0) item(key = "unreadable") {
        Meta(pluralStringResource(R.plurals.plant_page_unreadable, page.unreadable, page.unreadable.toString()),
            Modifier.padding(bottom = 12.dp))
    }
    if (page.diary.isEmpty()) item(key = "diary-empty") {
        HorizontalDivider()
        Text(stringResource(if (canLog) R.string.plant_page_diary_empty else R.string.plant_page_diary_empty_read),
            Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    page.diary.forEachIndexed { i, day ->
        val year = day.day.year
        if (year != (page.diary.getOrNull(i - 1)?.day?.year ?: today.year)) item(key = "year-$year", contentType = "year") {
            Text(year.toString(), Modifier.padding(top = 20.dp, bottom = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item(key = "day-${day.day}", contentType = "day") { Day(day, page, text, name, photos, actions) }
    }
}

/** An icon beside words grows with them, up to half again its size. */
@Composable
internal fun iconSize(size: Int) = size.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)

@Composable
private fun Day(
    day: DiaryDay, page: PlantPage, text: DiaryText, name: String, photos: PagePhotos, actions: DiaryActions,
) {
    val entries: @Composable () -> Unit = {
        val rows = remember(day) { mergeShelfHistory(day.entries, day.shelfPhotos) { it.at } }
        for (row in rows) when (row) {
            is ShelfHistoryRow.Written -> key(row.entry.id) {
                HistoryTarget(row.entry.id, actions.selected) { Entry(row.entry, page, text, name, photos, actions) }
            }
            is ShelfHistoryRow.Shelf -> key("shelf:" + row.shot.id) {
                HistoryShelfRow(row.shot, text, photos, showDay = false, open = actions.openShelf)
            }
        }
        if (day.lines.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Reading an old line back takes a while, so it isn't done again for every draw. [text] is for one language.
            for (line in day.lines) remember(line, text) { text.body(line) }?.let { body ->
                HistoryTarget(line.id, actions.selected) { Meta(body) }
            }
        }
    }
    Column {
        HorizontalDivider()
        if (largeText() || displayFormats.dates != DateStyle.DayFirst) Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(text.fullDate(day.day), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer)
            entries()
        } else Row(Modifier.padding(vertical = 14.dp)) {
            val spoken = text.fullDate(day.day)
            Column(Modifier.width(70.dp).clearAndSetSemantics {
                heading()
                contentDescription = spoken
            }) {
                val colour = MaterialTheme.colorScheme.onPrimaryContainer
                Text(day.day.day.toString(), color = colour,
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 24.sp, lineHeight = 26.sp))
                Text(text.month(day.day), color = colour, style = MaterialTheme.typography.labelMedium, softWrap = false)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(18.dp)) { entries() }
        }
    }
}

@Composable
private fun Entry(
    entry: DiaryEntry, page: PlantPage, text: DiaryText, name: String, photos: PagePhotos, actions: DiaryActions,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            val title = when (entry) {
                is DiaryCare -> text.title(entry, page.form)
                is DiaryNote -> text.title(entry)
            }
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            val time = when (entry) {
                is DiaryNote -> text.entryTime(entry.at, entry.kind)
                // A backdated care entry can have a made-up noon for sorting.
                is DiaryCare -> text.entryTime(entry.createdAt?.takeIf { it == entry.at }, null)
            }
            if (time != null) Meta(time)
            if (entry.canChange) EntryMenu(title, entry.canCorrect, { actions.correct(entry) }, { actions.delete(entry) })
        }
        when (entry) {
            is DiaryCare -> Care(entry, text)
            is DiaryNote -> Note(entry, text, name, photos, actions)
        }
    }
}

/** The three dots on an entry of a history, on a plant's page and a propagation's. */
@Composable
internal fun EntryMenu(title: String, canCorrect: Boolean, correct: () -> Unit, delete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.slim(12.dp)) {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_dots), "$title. ${stringResource(R.string.plant_page_more)}",
                modifier = Modifier.size(iconSize(24)), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(open, { open = false }) {
            if (canCorrect) DropdownMenuItem({ Text(stringResource(R.string.plant_page_correct)) }, {
                open = false
                correct()
            })
            DropdownMenuItem({ Text(stringResource(R.string.plant_page_delete), color = MaterialTheme.colorScheme.error) }, {
                open = false
                delete()
            })
        }
    }
}

/** A full touch target that takes only the height of a line of text. */
private fun Modifier.slim(beyondEnd: Dp = 0.dp) = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    layout(placeable.width - beyondEnd.roundToPx(), placeable.height / 2) { placeable.place(0, -placeable.height / 4) }
}

/** A kind of care from a newer version can be deleted but not corrected, because its rules aren't known here. */
private val DiaryEntry.canCorrect get() = when (this) {
    is DiaryCare -> canChange && kind != null
    is DiaryNote -> canCorrect
}

@Composable
private fun Care(entry: DiaryCare, text: DiaryText) {
    text.details(entry).ifEmpty { null }?.let { Text(it) }
    if (entry.doses.isNotEmpty()) Meta(entry.doses.joinToString("\n", transform = text::dose))
    entry.notes?.let { Text(it) }
}

@Composable
private fun Note(
    entry: DiaryNote, text: DiaryText, name: String, photos: PagePhotos, actions: DiaryActions,
) {
    val measured = measureLine(entry.measures)
    val body = remember(entry, text) { if (entry.mentions.isEmpty()) text.body(entry) else entry.text }
    // The line of an entry of measurements says what the values below it say
    if (!entry.isMeasured || measured == null) body?.let { LinkedNote(it, entry.mentions) }
    measured?.let { Text(it) }
    entry.link?.let { link ->
        val label = when (link.kind) {
            DiaryLinkKind.Plant -> R.string.plant_page_diary_open_plant
            DiaryLinkKind.Propagation -> R.string.plant_page_diary_open_propagation
            DiaryLinkKind.PestCase -> R.string.plant_page_diary_open_case
        }
        TextButton(onClick = { actions.openLink(link) }) { Text(stringResource(label)) }
    }
    if (entry.photos.isNotEmpty()) {
        val columns = when (entry.photos.size) { 1 -> 1; in 2..4 -> 2; else -> 3 }
        // On a wide screen the photo at the top stays the largest
        Column(Modifier.padding(top = 4.dp).widthIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in entry.photos.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (photo in row) photos.Show(photo, name, Modifier.weight(1f).aspectRatio(if (columns == 1) 1.5f else 1f),
                    large = columns == 1, shape = RoundedCornerShape(10.dp)) { actions.openPhoto(photo.id) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
            // The web often gives the photo the same words as the entry
            fun String.plain() = trim().trimEnd('.')
            for (caption in entry.photos.mapNotNull { it.description }.distinct()) {
                if (caption.plain() != entry.text?.plain()) Meta(caption)
            }
        }
    }
    entry.comesBackOn?.let {
        val label = if (entry.cameBack) R.string.plant_page_came_back else R.string.plant_page_comes_back
        Meta(stringResource(label, text.fullDate(it)))
    }
    if (entry.earlier.isNotEmpty()) {
        var open by rememberSaveable { mutableStateOf(false) }
        Row((if (largeText()) Modifier else Modifier.slim()).heightIn(min = 48.dp).clickable(role = Role.Button) { open = !open }.semantics {
            if (open) collapse { open = false; true } else expand { open = true; true }
        }, verticalAlignment = Alignment.CenterVertically) {
            Meta(stringResource(if (open) R.string.plant_page_earlier_versions else R.string.plant_page_edited))
            Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.padding(start = 4.dp).size(16.dp).rotate(if (open) 180f else 0f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open) for (version in entry.earlier.asReversed()) Column(Modifier.padding(bottom = 8.dp)) {
            version.day?.let { Meta(stringResource(R.string.plant_page_version, text.fullDate(it))) }
            Text(version.text ?: stringResource(R.string.plant_page_no_text), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * How many diary items come after the day that holds [id], year headings included. A list can then find that day from
 * its own end, since the diary is its last part. Null when [id] isn't in the diary.
 */
internal fun historyItemsAfter(days: List<DiaryDay>, id: String): Int? {
    val at = days.indexOfFirst { day -> day.entries.any { it.id == id } || day.lines.any { it.id == id } }
    if (at < 0) return null
    var after = 0
    for (i in at + 1 until days.size) {
        if (days[i].day.year != days[i - 1].day.year) after++
        after++
    }
    return after
}

/** Measured from the chart's list item, immediately before the diary heading. Includes year headings. */
internal fun historyEntryOffset(days: List<DiaryDay>, unreadable: Boolean, today: LocalDate, id: String): Int? {
    var offset = 2 + if (unreadable) 1 else 0
    var year = today.year
    for (day in days) {
        if (year != day.day.year) { offset++; year = day.day.year }
        if (day.entries.any { it.id == id } || day.lines.any { it.id == id }) return offset
        offset++
    }
    return null
}

@Composable
internal fun rememberHistoryJump(key: String): Pair<HistoryHit?, HistoryJump> {
    val scope = rememberCoroutineScope()
    var selected by remember(key) { mutableStateOf<HistoryHit?>(null) }
    val jump = remember(scope, key) { HistoryJump(scope) { selected = it } }
    DisposableEffect(jump) { onDispose { jump.cancel() } }
    return selected to jump
}

@Composable
internal fun HistoryTarget(id: String, hit: HistoryHit?, content: @Composable () -> Unit) {
    val marked = hit?.takeIf { it.id == id }
    val bring = remember { BringIntoViewRequester() }
    LaunchedEffect(marked) { if (marked?.takeScroll() == true) bring.bringIntoView() }
    // The content keeps its place in the tree, so an open menu stays open when the mark comes and goes
    val mark = if (marked == null) Modifier else Modifier.semantics { selected = true }
        .background(MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.shapes.small).padding(6.dp)
    val ink = if (marked == null) LocalContentColor.current else MaterialTheme.colorScheme.onTertiaryContainer
    CompositionLocalProvider(LocalContentColor provides ink) {
        Column(Modifier.fillMaxWidth().bringIntoViewRequester(bring).then(mark)) { content() }
    }
}
