package app.stikling.search

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.dictionary.DictionaryBrowser
import app.stikling.core.dictionary.DictionaryGroup
import app.stikling.core.dictionary.DictionaryHit
import app.stikling.core.dictionary.DictionaryPage
import app.stikling.core.dictionary.DictionarySearch
import app.stikling.core.dictionary.search
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.PlantNames
import app.stikling.core.search.GuideHit
import app.stikling.core.search.matchGuides
import app.stikling.dictionary.dictionaryPath
import app.stikling.dictionary.dictionaryText
import app.stikling.dictionary.lines
import app.stikling.guides.AppText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val LookupRowShape = RoundedCornerShape(12.dp)

/**
 * What names each group of the dictionary goes by: its name in the language of the app and in English, so a search
 * finds a group in both, as DictionaryLinks.Label does in the web app.
 */
@Composable
internal fun rememberDictionaryLabels(): Map<DictionaryGroup, List<String>> {
    val text = dictionaryText()
    return remember(text) { DictionaryGroup.entries.associateWith { text.searchNames(it) } }
}

/** The guides in the language the app is shown in, as the search matches them. Null while they are read. */
@Composable
internal fun rememberGuides(language: String): List<GuideHit>? {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val guides by produceState<List<GuideHit>?>(null, app, language) {
        value = withContext(Dispatchers.Default) {
            val shelf = try {
                app.texts.get(AppText.Guides, language)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The guides come with the app, so a file that can't be read leaves the search without them
                null
            }
            shelf?.groups?.flatMap { group -> group.guides.map { GuideHit(it.id, it.title, it.row) } } ?: emptyList()
        }
    }
    return guides
}

/** The guides this query finds, matching GuideLinks.Matching. Null while this exact query is looked up. */
@Composable
internal fun rememberGuideMatches(query: String, guides: List<GuideHit>?): List<GuideHit>? {
    if (query.isEmpty()) return emptyList()
    return key(query, guides) {
        val matches by produceState<List<GuideHit>?>(null) {
            value = if (guides == null) null else withContext(Dispatchers.Default) { matchGuides(query, guides) }
        }
        matches
    }
}

/** What the dictionary is searched through: its names laid out, and the name search, or null when there is none. */
internal class DictionaryLookup(val browser: DictionaryBrowser?, val suggester: NameSuggester?) {
    fun find(text: String, labels: Map<DictionaryGroup, List<String>>): DictionarySearch =
        browser?.search(text, suggester) { labels[it].orEmpty() } ?: DictionarySearch.Empty
}

/**
 * The dictionary and the name search, read once for the screen. Null while they are read. They are the app's own
 * names, so the search needs no records and no sign-in for them.
 */
@Composable
internal fun rememberDictionaryLookup(language: String): DictionaryLookup? {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val lookup by produceState<DictionaryLookup?>(null, app, language) {
        value = withContext(Dispatchers.Default) {
            try {
                val browser = app.names.browser(language)
                if (browser.isEmpty) DictionaryLookup(null, null)
                else DictionaryLookup(browser, NameSuggester(app.names.dictionary(), emptyList(), app.names.searchIndex(language)))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A name file that can't be read only takes the names out of the search
                DictionaryLookup(null, null)
            }
        }
    }
    return lookup
}

/** What the dictionary finds for this exact query. Null while this query is looked up. */
@Composable
internal fun rememberDictionaryMatches(
    query: String,
    lookup: DictionaryLookup?,
    labels: Map<DictionaryGroup, List<String>>,
): DictionarySearch? {
    if (query.isEmpty()) return DictionarySearch.Empty
    return key(query, lookup, labels) {
        val matches by produceState<DictionarySearch?>(null) {
            value = if (lookup == null) null else withContext(Dispatchers.Default) { lookup.find(query, labels) }
        }
        matches
    }
}

/**
 * SearchPanel's guides group and the folded dictionary group, below the Help answers. [open] shows the page a path
 * names, like "guide:hoyas" or the path of a page of the dictionary.
 */
internal fun LazyListScope.guideAndDictionaryRows(
    guides: List<GuideHit>,
    dictionary: DictionarySearch,
    query: String,
    dictionaryOpen: Boolean,
    onToggleDictionary: () -> Unit,
    open: (String) -> Unit,
) {
    if (guides.isNotEmpty()) {
        item(key = "guides:heading") { GroupTitle(R.string.search_guides_group, guides.size) }
        items(guides, key = { "guide:" + it.id }) { guide ->
            LookupRow(AnnotatedString(guide.title), guide.row) { open("guide:" + guide.id) }
        }
    }
    if (!dictionary.isEmpty) {
        item(key = "dictionary:heading") { GroupTitle(R.string.search_dictionary_group) }
        item(key = "dictionary:fold") {
            // The whole count, capped, so the row can say how many names matched
            val line = if (dictionary.many) stringResource(R.string.search_dictionary_names_many)
            else pluralStringResource(R.plurals.search_dictionary_names, dictionary.count, dictionary.count)
            DictionaryFoldRow(line, dictionaryOpen, onToggleDictionary)
        }
        if (dictionaryOpen) {
            items(dictionary.shownGroups, key = { "dictionary:group:" + it.group.name }) { group ->
                val text = dictionaryText()
                LookupRow(AnnotatedString(text.group(group.group)), text.counts(group.genera, group.species)) {
                    open(dictionaryPath(DictionaryPage.Group(group.group)))
                }
            }
            items(dictionary.shownNames, key = { hit ->
                "dictionary:name:${hit.page.id}:${hit.name.genus}:${hit.name.species.orEmpty()}:${hit.name.cultivar.orEmpty()}:${hit.name.formerly.orEmpty()}"
            }) { hit ->
                val (title, line) = dictionaryHitLines(hit)
                LookupRow(title, line) { open(dictionaryPath(hit.page)) }
            }
            item(key = "dictionary:all") {
                LookupRow(AnnotatedString(stringResource(R.string.search_dictionary_all)), null) {
                    open(dictionaryPath(DictionaryPage.Index, query))
                }
            }
        }
    }
}

/**
 * A name found in the dictionary as the web's DictionaryHitRow shows it: an old name alone with what it is called now
 * under it, or the botanical name with the everyday name under it.
 */
@Composable
private fun dictionaryHitLines(hit: DictionaryHit): Pair<AnnotatedString, String?> {
    val old = hit.name.formerly
    if (old != null) {
        val now = PlantNames.botanical(hit.name.genus, hit.name.species, hit.name.cultivar).orEmpty()
        return AnnotatedString(old, SpanStyle(fontStyle = FontStyle.Italic)) to
            stringResource(R.string.wishes_name_now, now)
    }
    // The line under a plant name needs no words of its own
    return hit.name.lines("")
}

/** A group heading as the other groups have it: the name in capitals, and how many when there are several. */
@Composable
private fun GroupTitle(@StringRes label: Int, count: Int? = null) {
    val locale = LocalConfiguration.current.locales[0]
    val name = stringResource(label).uppercase(locale)
    SearchPageHeading(if (count == null) name else stringResource(R.string.search_group_heading, name, count))
}

/** The row of the dictionary group, with its Show button beside the number of names it found. */
@Composable
private fun DictionaryFoldRow(line: String, expanded: Boolean, toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(LookupRowShape).background(colors.surface)
            .border(1.dp, colors.outlineVariant, LookupRowShape)
            .heightIn(min = 48.dp).padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(line, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
        val label = stringResource(if (expanded) R.string.search_show_fewer else R.string.search_dictionary_show)
        TextButton(
            onClick = toggle,
            // Read by itself, the button says what it folds and whether that is open
            modifier = Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp).semantics {
                contentDescription = "$label, $line"
                if (expanded) collapse { toggle(); true } else expand { toggle(); true }
            },
        ) {
            Text(label)
        }
    }
}

/** A guide, a group of the dictionary or a name found there, as a row that opens its page. */
@Composable
private fun LookupRow(title: AnnotatedString, line: String?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(LookupRowShape).background(colors.surface)
            .border(1.dp, colors.outlineVariant, LookupRowShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .heightIn(min = 48.dp).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
        line?.takeIf { it.isNotEmpty() }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = colors.onSurfaceVariant)
        }
    }
}
