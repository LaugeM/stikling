package app.stikling.dictionary

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.Announced
import app.stikling.CollectionView
import app.stikling.Loading
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.dictionary.DictionaryBrowser
import app.stikling.core.dictionary.DictionaryGroup
import app.stikling.core.dictionary.DictionaryHit
import app.stikling.core.dictionary.DictionaryPage
import app.stikling.core.dictionary.FamilySummary
import app.stikling.core.dictionary.GenusSummary
import app.stikling.core.dictionary.GroupSummary
import app.stikling.core.dictionary.OwnNames
import app.stikling.core.names.NameSuggestion
import app.stikling.core.names.PlantNames
import app.stikling.plants.Retry
import app.stikling.problems.BackButton
import app.stikling.problems.Body
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.OpenRow
import app.stikling.problems.QuietButton
import app.stikling.rememberKeptListState
import app.stikling.wishes.wishFallbacks
import kotlinx.coroutines.launch

/** Where the pages of the dictionary lead. */
internal class DictionaryLinks(
    val back: () -> Unit, val backLabel: String,
    /** Opens a page on top of this one, like "plant:id". */
    val open: (String) -> Unit,
    /** Opens a form of its own kind about something, such as a new plant with the name of a page. */
    val form: (kind: String, about: String) -> Unit,
) {
    fun page(page: DictionaryPage) = open(dictionaryPath(page))
}

/** What [app.stikling.plants.OpenPages] calls a page of the dictionary. */
internal fun dictionaryPath(page: DictionaryPage = DictionaryPage.Index) = "dictionary:${page.id}"

/** A list longer than this has the letters to jump to, as on the web. */
private const val LETTERS_FROM = 40

/** Any page of the plant dictionary. */
@Composable
internal fun DictionaryRoute(
    page: DictionaryPage, view: CollectionView, active: ActiveRecords, links: DictionaryLinks,
    model: DictionaryViewModel = viewModel(key = "dictionary|${active.space.owner.name}|${active.space.id}", factory = DictionaryViewModel.Factory),
) {
    val language = stringResource(R.string.today_language)
    val resources = LocalResources.current
    var attempt by remember { mutableIntStateOf(0) }
    DisposableEffect(model) {
        model.enter()
        onDispose { model.leave() }
    }
    LifecycleStartEffect(model) {
        model.start()
        onStopOrDispose { model.stop() }
    }
    LaunchedEffect(model, active, view.revision, language, attempt) { model.load(active, view.revision, language, wishFallbacks(resources)) }
    val retry = {
        model.retry()
        attempt++
        Unit
    }
    val browser = model.browser
    if (browser == null || browser.isEmpty) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BackButton(links.backLabel, links.back)
            NameTitle(stringResource(R.string.dictionary_title), italic = false)
            if (browser == null) Loading(Modifier.padding(16.dp)) else Retry(R.string.dictionary_could_not_load, retry)
        }
        return
    }
    val own = model.own ?: OwnNames.Empty
    when (page) {
        DictionaryPage.Index -> IndexPage(browser, model, own, view.space.id, links)
        is DictionaryPage.Group -> GroupPage(browser, page.group, own, view.space.id, links)
        is DictionaryPage.Family -> FamilyPage(browser, page.name, own, view.space.id, links)
        is DictionaryPage.Genus, is DictionaryPage.Species, is DictionaryPage.Cultivar ->
            EntryPage(page, browser, model, view, active, links, retry)
    }
}

/** What a search found. [text] is what was searched for, so an old answer isn't taken for the one to what is typed now. */
private class Found(
    val text: String, val groups: List<GroupSummary>, val families: List<FamilySummary>, val names: List<DictionaryHit>, val complete: Boolean,
) {
    val nothing get() = groups.isEmpty() && families.isEmpty() && names.isEmpty()
}

@Composable
private fun IndexPage(browser: DictionaryBrowser, model: DictionaryViewModel, own: OwnNames, space: String, links: DictionaryLinks) {
    val text = dictionaryText()
    var query by rememberSaveable(space) { mutableStateOf("") }
    val search = query.trim()
    if (search.isNotEmpty()) LaunchedEffect(model) { model.wantSearch() }
    val suggester = model.suggester
    val have = worked(browser, own) { browser.ownByGroup(own) }.orEmpty()
    val found = worked(browser, suggester, search, text) {
        if (search.isEmpty()) null else Found(
            search, browser.groupsMatching(search, text::searchNames), browser.familiesMatching(search),
            suggester?.let { browser.namesMatching(it, search) }.orEmpty(), suggester != null,
        )
    }
    val now = stringResource(R.string.dictionary_old_is_now)
    // A search that is brought back has its rows a moment later
    var ready by remember { mutableStateOf(search.isEmpty()) }
    LaunchedEffect(search, found) { if (search.isEmpty() || found?.complete == true) ready = true }
    val list = rememberKeptListState(space, ready)
    val groupRow: @Composable (GroupSummary) -> Unit = { group ->
        OpenRow(text.group(group.group), { links.page(DictionaryPage.Group(group.group)) }, DictionaryText.icon(group.group), alertTile = false) {
            val mine = have[group.group] ?: 0
            Muted(listOfNotNull(text.counts(group.genera, group.species),
                if (mine > 0) stringResource(R.string.dictionary_you_have_short, text.number(mine)) else null).joinToString(" · "))
        }
    }
    val familyRow: @Composable (FamilySummary) -> Unit = { family ->
        NameRow(AnnotatedString(family.name), text.counts(family.genera, family.species), italic = false) {
            links.page(DictionaryPage.Family(family.name))
        }
    }
    PageList("dictionary", list) {
        item(key = "back") { BackButton(links.backLabel, links.back) }
        item(key = "title") { NameTitle(stringResource(R.string.dictionary_title), italic = false) }
        item(key = "intro") { Muted(stringResource(R.string.dictionary_intro)) }
        item(key = "search") { SearchField(stringResource(R.string.dictionary_search_placeholder), query) { query = it } }
        if (search.isEmpty()) {
            item(key = "groups") { Heading(stringResource(R.string.dictionary_groups_heading), Modifier.padding(top = 8.dp)) }
            items(browser.groups, key = { "group " + it.group.name }, contentType = { "group" }) { groupRow(it) }
            item(key = "families") { Heading(stringResource(R.string.dictionary_families_heading), Modifier.padding(top = 8.dp)) }
            items(browser.families, key = { "family " + it.name }, contentType = { "name" }) { familyRow(it) }
            item(key = "sources") { QuietButton(stringResource(R.string.plant_names_title), true, { links.open("plant-names:") }) }
        } else {
            // It is read out, and stays while the next letter is searched for
            item(key = "nothing") {
                Announced {
                    if (found != null && found.nothing && found.complete && found.text == search) Column {
                        Body(stringResource(R.string.dictionary_search_nothing, search))
                        QuietButton(stringResource(R.string.dictionary_search_clear), true, { query = "" })
                    }
                }
            }
            if (found != null) {
                items(found.groups, key = { "group " + it.group.name }, contentType = { "group" }) { groupRow(it) }
                items(found.families, key = { "family " + it.name }, contentType = { "name" }) { familyRow(it) }
                items(found.names, contentType = { "name" }) { hit ->
                    val (title, line) = hit.name.lines(now)
                    NameRow(title, line, italic = false) { links.page(hit.page) }
                }
            }
        }
    }
}

/** The botanical name with its everyday name under it, or an old name with what it goes by now. */
internal fun NameSuggestion.lines(now: String): Pair<AnnotatedString, String?> {
    val old = formerly
    if (old != null) return AnnotatedString(old, SpanStyle(fontStyle = FontStyle.Italic)) to
        now.format(old, PlantNames.botanical(genus, species, cultivar))
    val latin = PlantNames.botanical(genus, species, null).orEmpty()
    val whole = PlantNames.botanical(genus, species, cultivar).orEmpty()
    return buildAnnotatedString {
        if (whole.startsWith(latin)) {
            withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(latin) }
            append(whole.substring(latin.length))
        } else append(whole)
    } to everyday
}

@Composable
private fun GroupPage(browser: DictionaryBrowser, group: DictionaryGroup, own: OwnNames, space: String, links: DictionaryLinks) {
    val text = dictionaryText()
    val summary = remember(browser, group) { browser.groups.first { it.group == group } }
    val genera = remember(browser, group) { browser.generaIn(group) }
    GenusList(genera, own, space, links, showFamily = true) {
        item(key = "title") { NameTitle(text.group(group), italic = false) }
        if (genera.isEmpty()) item(key = "empty") { Body(stringResource(R.string.dictionary_group_empty)) }
        else item(key = "counts") { Counts(summary.genera, summary.species, genera, own) }
    }
}

@Composable
private fun FamilyPage(browser: DictionaryBrowser, name: String, own: OwnNames, space: String, links: DictionaryLinks) {
    val text = dictionaryText()
    val family = remember(browser, name) { browser.family(name) } ?: return NotFound(links) { links.page(DictionaryPage.Index) }
    val genera = remember(browser, family) { browser.generaInFamily(family.name) }
    GenusList(genera, own, space, links, showFamily = false) {
        item(key = "title") { NameTitle(family.name, italic = false) }
        item(key = "counts") {
            Column {
                Counts(family.genera, family.species, genera, own)
                QuietButton(stringResource(R.string.dictionary_part_of, text.group(family.group)), true,
                    { links.page(DictionaryPage.Group(family.group)) })
            }
        }
    }
}

@Composable
private fun Counts(count: Int, species: Int, genera: List<GenusSummary>, own: OwnNames) {
    val text = dictionaryText()
    val have = remember(genera, own) { own.count(genera) }
    Muted(listOfNotNull(text.counts(count, species),
        if (have > 0) stringResource(R.string.dictionary_you_have_short, text.number(have)) else null).joinToString(" · "))
}

/** The genera of a group or a family, with the letters to jump to when there are many. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GenusList(
    genera: List<GenusSummary>, own: OwnNames, space: String, links: DictionaryLinks, showFamily: Boolean, head: LazyListScope.() -> Unit,
) {
    val text = dictionaryText()
    val list = rememberKeptListState(space, ready = true)
    val scope = rememberCoroutineScope()
    val letters = remember(genera) { if (genera.size > LETTERS_FROM) letterStarts(genera.map { it.name }) else emptyList() }
    var stripHeight by remember { mutableIntStateOf(0) }
    PageList("dictionary-genera", list) {
        // Counted, so a letter knows how many rows are above the first genus
        item(key = "back") { BackButton(links.backLabel, links.back) }
        head()
        if (letters.isNotEmpty()) stickyHeader(key = "letters") {
            LazyRow(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).onSizeChanged { stripHeight = it.height }
                .testTag("letters")) {
                items(letters, key = { it.first }) { (letter, at) ->
                    val label = stringResource(R.string.dictionary_jump_to, letter.toString())
                    TextButton({
                        scope.launch {
                            val first = list.layoutInfo.totalItemsCount - genera.size
                            // The letters stay at the top and would cover the row
                            list.scrollToItem(first + at, -stripHeight)
                        }
                    }, Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp).semantics { contentDescription = label }) { Text(letter.toString()) }
                }
            }
        }
        items(genera, contentType = { "name" }) { genus ->
            val have = own.count(genus.name)
            NameRow(AnnotatedString(genus.name), text.genusLine(genus, showFamily),
                if (have > 0) stringResource(R.string.dictionary_you_have, text.number(have)) else null) { links.page(DictionaryPage.Genus(genus.name)) }
        }
    }
}

/** For a name that has no page, like one from an older version of the dictionary. */
@Composable
internal fun NotFound(links: DictionaryLinks, button: String = stringResource(R.string.dictionary_back_to_dictionary), go: () -> Unit) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BackButton(links.backLabel, links.back)
        NameTitle(stringResource(R.string.dictionary_title), italic = false)
        Body(stringResource(R.string.dictionary_not_found))
        OutlineButton(button, go)
    }
}
