package app.stikling.dictionary

import app.stikling.displayFormats
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import app.stikling.CollectionView
import app.stikling.Loading
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.dictionary.CollectionSummary
import app.stikling.core.plants.PlantReader
import app.stikling.core.dictionary.CountRow
import app.stikling.core.dictionary.LongestHeld
import app.stikling.largeText
import app.stikling.plants.Retry
import app.stikling.problems.BackButton
import app.stikling.problems.Body
import app.stikling.problems.Heading
import app.stikling.problems.OpenRow
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.QuietButton
import app.stikling.rememberKeptListState
import java.util.Locale
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.todayIn

/** How many bars are shown before the rest are asked for. */
private const val PREVIEW = 10

/** The list of the plants of one genus, or of the ones without one. */
internal fun genusPlantsPage(genus: String?) = "genus-plants:" + genus?.let(Uri::encode).orEmpty()

private class Counted(val summary: CollectionSummary, val today: LocalDate, val longest: PlantCardData?)

/** Opens the lists the figures count, from their beginning. */
internal class CollectionLists(val plants: () -> Unit, val propagations: () -> Unit)

private class Figure(val number: String, val word: String, val open: (() -> Unit)? = null)

/** What the collection is made of: how many plants, of what, where, and how the cuttings are doing. */
@Composable
internal fun CollectionScreen(
    app: StiklingApplication, active: app.stikling.ActiveRecords, view: CollectionView, backLabel: String, back: () -> Unit, open: (String) -> Unit,
    /** Null for someone who can't add plants. */
    addPlant: (() -> Unit)?, lists: CollectionLists?,
) = key(view.space) {
    val language = stringResource(R.string.today_language)
    val read = rememberRead(view, active, language) {
        val zone = TimeZone.currentSystemDefault()
        val today = Clock.System.todayIn(zone)
        val store = app.records.open()
        val summary = CollectionSummary.load(store, view.space, today, zone, language)
        val longest = summary.longest?.let { PlantReader(store, view.space, zone).loadOne(it.plantId) }
        Counted(summary, today, longest?.let { PlantCardData(it, app.names.everyday(store.everydayLanguage(active, language, zone))) })
    }
    val text = dictionaryText()
    var allGenera by rememberSaveable { mutableStateOf(false) }
    var allRooms by rememberSaveable { mutableStateOf(false) }
    val counted = read.value
    PageList("collection-page", rememberKeptListState(view.space.id, ready = counted != null)) {
        item(key = "back") { BackButton(backLabel, back) }
        item(key = "title") { NameTitle(stringResource(R.string.collection_title), italic = false) }
        item(key = "catalogue") { QuietButton(stringResource(R.string.catalogueprint_heading), true, { open("catalogue:") }) }
        item(key = "dictionary") { QuietButton(stringResource(R.string.dictionary_browse_link), true, { open(dictionaryPath()) }) }
        if (counted == null) {
            item(key = "wait") { if (read.failed) Retry(R.string.dictionary_collection_failed, read.retry) else Loading(Modifier.padding(16.dp)) }
            return@PageList
        }
        val summary = counted.summary
        if (summary.plants == 0) {
            item(key = "empty") {
                Panel {
                    Body(stringResource(R.string.collection_empty))
                    if (addPlant != null) {
                        PrimaryButton(stringResource(R.string.plant_form_add), true, addPlant)
                        QuietButton(stringResource(R.string.collection_import), true, { open("plant-import:") })
                    }
                }
            }
            return@PageList
        }
        item(key = "numbers") {
            Numbers(listOf(
                Figure(text.number(summary.plants), pluralStringResource(R.plurals.collection_plant, summary.plants), lists?.plants),
                Figure(text.number(summary.species), pluralStringResource(R.plurals.collection_species, summary.species)),
                Figure(text.number(summary.genera), pluralStringResource(R.plurals.collection_genus, summary.genera)),
            ))
        }
        summary.longest?.let { longest ->
            section("longest", R.string.collection_longest)
            item(key = "longest plant") {
                val row = counted.longest
                if (row != null) PlantNameCard(view, row, { open("plant:${longest.plantId}") }, since(longest, counted.today))
                else OpenRow(longest.name, { open("plant:${longest.plantId}") }, R.drawable.ic_plants, alertTile = false) { Body(since(longest, counted.today)) }
            }
        }
        section("genera", R.string.collection_by_genus)
        bars(summary.byGenus, allGenera, text, R.string.collection_no_genus, italic = true, { allGenera = true }) { row ->
            { open(genusPlantsPage(row.name)) }
        }
        // Plants without a room alone aren't worth a section
        if (summary.byRoom.any { it.name != null }) {
            section("rooms", R.string.collection_by_room)
            bars(summary.byRoom, allRooms, text, R.string.collection_no_room, italic = false, { allRooms = true }) { row ->
                row.id?.let { id -> { open("room-plants:$id") } }
            }
        }
        if (summary.anyPropagations) {
            section("propagations", R.string.collection_propagations)
            item(key = "propagation numbers") {
                Numbers(listOf(Figure(text.number(summary.rootingNow), stringResource(R.string.collection_rooting_now), lists?.propagations),
                    Figure(text.number(summary.rootedThisYear), stringResource(R.string.collection_rooted_this_year), lists?.propagations)))
            }
        }
    }
}

private fun LazyListScope.section(key: String, title: Int) =
    item(key = key) { Heading(stringResource(title), Modifier.padding(top = 12.dp)) }

/** Big figures with what they count, beside each other when the text leaves room for it. One that opens a list has the colour of a link. */
@Composable
private fun Numbers(numbers: List<Figure>) = Panel {
    val colors = MaterialTheme.colorScheme
    val one: @Composable (Figure, Modifier) -> Unit = { figure, modifier ->
        val color = if (figure.open == null) colors.onSurface else colors.primary
        Column((figure.open?.let { modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = it) } ?: modifier)
            .semantics(mergeDescendants = true) { }.heightIn(min = 48.dp)) {
            Text(figure.number, style = MaterialTheme.typography.headlineLarge, color = color)
            Text(figure.word, style = MaterialTheme.typography.bodyLarge, color = color)
        }
    }
    if (largeText()) for (number in numbers) one(number, Modifier.fillMaxWidth())
    else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { for (number in numbers) one(number, Modifier.weight(1f)) }
}

private fun LazyListScope.bars(
    rows: List<CountRow>, all: Boolean, text: DictionaryText, none: Int, italic: Boolean, showAll: () -> Unit,
    /** What tapping a row does, or null for a row that leads nowhere. */
    open: (CountRow) -> (() -> Unit)?,
) {
    val most = rows.maxOf { it.count }
    items(if (all) rows else rows.take(PREVIEW), contentType = { "bar" }) { row ->
        CountBar(row.name ?: stringResource(none), italic && row.name != null, text.number(row.count),
            if (most == 0) 0f else row.count.toFloat() / most, open(row))
    }
    if (!all && rows.size > PREVIEW) item(contentType = "all") {
        QuietButton(stringResource(R.string.collection_show_all, text.number(rows.size)), true, showAll)
    }
}

/** A name with its count and a bar as long as its share of the longest one. */
@Composable
private fun CountBar(name: String, italic: Boolean, count: String, share: Float, onClick: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(colors.surface).border(1.dp, colors.outlineVariant, shape)
            .then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick))
            .semantics(mergeDescendants = true) { }.heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(name, Modifier.weight(1f), color = colors.onSurface, style = MaterialTheme.typography.bodyLarge,
                fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal)
            Text(count, color = colors.onSurface, style = MaterialTheme.typography.bodyLarge)
        }
        Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(colors.surfaceVariant)) {
            if (share > 0) Box(Modifier.fillMaxWidth(share).height(8.dp).clip(RoundedCornerShape(4.dp)).background(colors.primary))
        }
    }
}

/** "Since 12 May 2021, 3 years", as exactly as the day is known. */
@Composable
private fun since(longest: LongestHeld, today: LocalDate): String {
    val locale = Locale.forLanguageTag(if (stringResource(R.string.today_language) == "da") "da-DK" else "en-GB")
    val pattern = if (longest.yearOnly) "yyyy" else if (longest.monthOnly) "MMMM yyyy" else stringResource(R.string.plant_page_format_day_year)
    val date = longest.since.toJavaLocalDate().format(displayFormats.date(pattern, locale))
    val months = longest.months(today)
    val length = when {
        months >= 12 -> pluralStringResource(R.plurals.collection_years, months / 12, months / 12)
        months >= 1 -> pluralStringResource(R.plurals.collection_months, months, months)
        else -> stringResource(R.string.dictionary_less_than_month)
    }
    return stringResource(R.string.dictionary_since, date, length)
}
