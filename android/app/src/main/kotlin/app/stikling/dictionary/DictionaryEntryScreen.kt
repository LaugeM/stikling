package app.stikling.dictionary

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.Announced
import app.stikling.CollectionView
import app.stikling.Loading
import app.stikling.R
import app.stikling.core.dictionary.CultivarSummary
import app.stikling.core.dictionary.DictionaryBrowser
import app.stikling.core.dictionary.DictionaryGroup
import app.stikling.core.dictionary.DictionaryPage
import app.stikling.core.dictionary.GenusAreas
import app.stikling.core.dictionary.GenusEntry
import app.stikling.core.dictionary.NoteName
import app.stikling.core.dictionary.SpeciesSummary
import app.stikling.core.names.NoteLevel
import app.stikling.problems.BackButton
import app.stikling.problems.Body
import app.stikling.problems.Buttons
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.QuietButton
import app.stikling.problems.SecondaryButton
import app.stikling.rememberKeptListState

/** A genus with more species than this has a box to filter them by, as on the web. */
private const val FILTER_FROM = 30

/** How many areas a species page names before the rest are asked for. */
private const val SHOWN_AREAS = 6

private val Italic = SpanStyle(fontStyle = FontStyle.Italic)

/** What is written about one name, laid out before it is shown since the biggest genus has a few thousand species. */
private class Entry(
    val genus: String, val species: String?, val cultivar: String?, val everyday: String?, val family: String?, val group: DictionaryGroup,
    val cultivars: List<CultivarSummary>, val names: GenusEntry? = null, val oldNames: List<String> = emptyList(),
) {
    /** The name as it is read out. */
    val full get() = when {
        cultivar != null -> listOfNotNull("'$cultivar'", genus, species).joinToString(" ")
        species != null -> "$genus $species"
        else -> genus
    }
    val level get() = if (cultivar != null) NoteLevel.Cultivar else if (species != null) NoteLevel.Species else NoteLevel.Genus
}

/** [entry] is null when the dictionary has no such name. */
private class Looked(val page: DictionaryPage, val entry: Entry?)

private fun DictionaryBrowser.entry(page: DictionaryPage): Entry? = when (page) {
    is DictionaryPage.Genus -> genus(page.name)?.let { Entry(it.name, null, null, it.everyday, it.family, it.group, it.cultivars, it) }
    is DictionaryPage.Species -> species(page.genus, page.name)?.let {
        Entry(it.genus, it.name, null, it.everyday, it.family, it.group, it.cultivars, oldNames = it.oldNames)
    }
    is DictionaryPage.Cultivar -> cultivar(page.genus, page.name, page.species)?.let {
        Entry(it.genus, it.species, it.name, it.everyday, it.family, it.group, emptyList())
    }
    else -> null
}

/** The page of a genus, a species or a cultivar. */
@Composable
internal fun EntryPage(
    page: DictionaryPage, browser: DictionaryBrowser, model: DictionaryViewModel, view: CollectionView, active: ActiveRecords,
    links: DictionaryLinks, retry: () -> Unit,
) {
    LaunchedEffect(model) { model.wantRegions() }
    val looked = worked(browser, page) { Looked(page, browser.entry(page)) }?.takeIf { it.page == page }
    if (looked == null) {
        Column(Modifier.padding(16.dp)) {
            BackButton(links.backLabel, links.back)
            Loading(Modifier.padding(16.dp))
        }
        return
    }
    val entry = looked.entry ?: run {
        val genus = remember(browser, page) { (page as? DictionaryPage.Genus)?.name ?: (page as? DictionaryPage.Species)?.genus ?: (page as DictionaryPage.Cultivar).genus }
        val found = remember(browser, genus) { browser.mostSpecific(genus, null, null) }
        return if (found is DictionaryPage.Genus && page !is DictionaryPage.Genus) NotFound(links, found.name) { links.page(found) }
        else NotFound(links) { links.page(DictionaryPage.Index) }
    }
    val now = entry.names?.now
    if (now != null) OldGenus(entry.names, now, browser, view.space.id, links)
    else NamePage(entry, browser, model, view, active, links, retry)
}

/** An old genus only says what it is now, and what its species are called. */
@Composable
private fun OldGenus(genus: GenusEntry, now: String, browser: DictionaryBrowser, space: String, links: DictionaryLinks) {
    PageList("dictionary-name", rememberKeptListState(space, ready = true)) {
        item(key = "back") { BackButton(links.backLabel, links.back) }
        item(key = "title") { NameTitle(genus.name, italic = true) }
        item(key = "now") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Body(stringResource(R.string.dictionary_old_genus, genus.name, now))
                NameRow(AnnotatedString(now), null) { links.page(DictionaryPage.Genus(now)) }
            }
        }
        oldNames(genus, browser, links)
    }
}

private fun LazyListScope.oldNames(genus: GenusEntry, browser: DictionaryBrowser, links: DictionaryLinks) {
    if (genus.oldNames.isEmpty()) return
    item(key = "old names") { Heading(stringResource(R.string.dictionary_old_names_heading), Modifier.padding(top = 8.dp)) }
    items(genus.oldNames, contentType = { "old" }) { old ->
        val line = stringResource(R.string.dictionary_old_is_now, "${genus.name} ${old.old}", "${old.nowGenus} ${old.nowSpecies}")
        // Only a name with a page of its own can be opened
        val page = remember(browser, old) { browser.speciesPage(old.nowGenus, old.nowSpecies) }
        if (page == null) Body(line, Modifier.padding(vertical = 6.dp)) else FactLink(line) { links.page(page) }
    }
}

@Composable
private fun NamePage(
    entry: Entry, browser: DictionaryBrowser, model: DictionaryViewModel, view: CollectionView, active: ActiveRecords, links: DictionaryLinks,
    retry: () -> Unit,
) {
    val text = dictionaryText()
    val own = model.own
    val names = model.names
    val noteName = remember(names, entry) { names?.let { NoteName.of(it, entry.level, entry.genus, entry.species, entry.cultivar) } }
    LaunchedEffect(noteName, active, view.revision) { if (noteName != null) model.loadNote(active, noteName) }
    val yours = worked(own, entry) { own?.yours(entry.genus, entry.species, entry.cultivar) }
    val cards = dictionaryCards(view, active, yours)
    val regions = model.regions
    val areas = worked(regions, entry.genus) { regions?.genus(entry.genus) }
    var filter by rememberSaveable(active.space.id) { mutableStateOf("") }
    var allAreas by rememberSaveable(active.space.id) { mutableStateOf(false) }
    val all = entry.names?.species.orEmpty()
    val wanted = filter.trim()
    // A few thousand short names at most, so the answer is always the one to what is typed
    val shown = remember(entry, wanted) { if (wanted.isEmpty()) all else all.matching(wanted) }

    var draft by rememberSaveable(active.space.id, stateSaver = NoteDraft.saver) { mutableStateOf<NoteDraft?>(null) }
    draft?.let { open -> NoteSheet(open, entry.full, active, model) { draft = it } }

    val note = noteName?.let { model.notes[it] }
    val yoursLinks = YoursLinks(
        plant = { links.open("plant:$it") }, propagation = { links.open("propagation:$it") },
        // Someone who can't edit a wish sees it in the list
        wish = { if (active.canEdit) links.form("wish-edit", it) else links.open("wishlist:") },
        results = { links.open("results:") },
        editNote = {
            if (note != null) NoteDraft.of(note).let {
                model.startForm(it.form)
                draft = it
            }
        }.takeIf { active.canEdit },
        retry = {
            if (noteName != null) model.loadNote(active, noteName)
            if (model.ownFailed) retry()
        },
    )
    val about = when {
        entry.cultivar != null -> DictionaryPage.Cultivar(entry.genus, entry.cultivar, entry.species)
        entry.species != null -> DictionaryPage.Species(entry.genus, entry.species)
        else -> DictionaryPage.Genus(entry.genus)
    }.id

    // The person's own things are above the species, so the place is found again when they are there
    val noteFailed = note == null && noteName != null && model.failedNote == noteName
    val ownFailed = model.ownFailed && own == null
    val ready = names != null && (yours != null || ownFailed) && (note != null || noteFailed || noteName == null)
    PageList("dictionary-name", rememberKeptListState(active.space.id, ready)) {
        item(key = "back") { BackButton(links.backLabel, links.back) }
        item(key = "title") {
            Column {
                Up(entry, browser, links)
                NameTitle(if (entry.cultivar != null) "'${entry.cultivar}'" else entry.full, italic = entry.cultivar == null)
                entry.everyday?.let { Body(it, Modifier.padding(top = 4.dp)) }
            }
        }
        if (active.canEdit) item(key = "add") {
            Buttons {
                PrimaryButton(stringResource(R.string.dictionary_add_as_plant), true, { links.form("new", about) })
                SecondaryButton(stringResource(R.string.dictionary_add_to_wishlist), true, { links.form("wish-new", about) })
            }
        }
        item(key = "facts") {
            Panel {
                entry.family?.let { family ->
                    FactRow(stringResource(R.string.dictionary_fact_family)) { FactLink(family) { links.page(DictionaryPage.Family(family)) } }
                }
                if (entry.names != null) app.stikling.guides.GenusGuideFact(entry.genus, entry.family)
                FactRow(stringResource(R.string.dictionary_fact_group)) { FactLink(text.group(entry.group)) { links.page(DictionaryPage.Group(entry.group)) } }
                if (entry.names != null) {
                    FactRow(stringResource(R.string.dictionary_fact_species)) { Body(text.number(all.size)) }
                    if (entry.cultivars.isNotEmpty())
                        FactRow(stringResource(R.string.dictionary_fact_cultivars)) { Body(text.number(entry.cultivars.size)) }
                }
                if (entry.species != null && entry.cultivar == null) {
                    val wild = remember(areas, entry, text) { areas?.of(entry.species)?.let(text::areas).orEmpty() }
                    if (wild.isNotEmpty()) FactRow(stringResource(R.string.dictionary_fact_grows_wild)) {
                        Column {
                            Body((if (allAreas) wild else wild.take(SHOWN_AREAS)).joinToString(", "))
                            val rest = wild.size - SHOWN_AREAS
                            if (!allAreas && rest > 0) QuietButton(text.count(R.plurals.dictionary_native_more, rest), true, { allAreas = true })
                        }
                    }
                    if (entry.oldNames.isNotEmpty()) FactRow(stringResource(R.string.dictionary_fact_also_known_as)) {
                        Text(AnnotatedString(entry.oldNames.joinToString(", "), Italic))
                    }
                }
                app.stikling.speciesfacts.SpeciesFactsLink(active.space.id, entry.genus, entry.species, entry.cultivar)
            }
        }
        yours(note, noteFailed, yours, ownFailed, yoursLinks, view, cards)

        if (all.isNotEmpty()) {
            item(key = "species") {
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Heading(stringResource(R.string.dictionary_species_heading, text.number(shown.size)))
                    if (all.size > FILTER_FROM) SearchField(stringResource(R.string.dictionary_filter_species), filter) { filter = it }
                    Announced { if (shown.isEmpty()) Muted(stringResource(R.string.dictionary_filter_nothing, wanted)) }
                }
            }
            items(shown, contentType = { "name" }) { species ->
                val have = own?.count(entry.genus, species.name) ?: 0
                NameRow(AnnotatedString("${entry.genus} ${species.name}"), species.line(areas, text),
                    if (have > 0) stringResource(R.string.dictionary_you_have, text.number(have)) else null) {
                    links.page(DictionaryPage.Species(entry.genus, species.name))
                }
            }
        }
        if (entry.cultivars.isNotEmpty()) {
            item(key = "cultivars") { Heading(stringResource(R.string.dictionary_cultivars_heading, text.number(entry.cultivars.size)), Modifier.padding(top = 8.dp)) }
            items(entry.cultivars, contentType = { "name" }) { cultivar ->
                // On the page of a species every one of them is that species
                val of = cultivar.species?.takeIf { entry.names != null }?.let { "${entry.genus} $it" }
                NameRow(AnnotatedString("'${cultivar.name}'"), listOfNotNull(of, cultivar.everyday).joinToString(" · "), italic = false) {
                    links.page(DictionaryPage.Cultivar(entry.genus, cultivar.name, cultivar.species))
                }
            }
        }
        entry.names?.let { oldNames(it, browser, links) }
    }
}

/** The way up from a name: a cultivar to its species, and a species to its genus. */
@Composable
private fun Up(entry: Entry, browser: DictionaryBrowser, links: DictionaryLinks) {
    if (entry.species == null && entry.cultivar == null) return
    val (name, page) = remember(browser, entry) {
        val species = entry.species?.takeIf { entry.cultivar != null }?.let { browser.speciesPage(entry.genus, it) }
        if (species != null) "${species.genus} ${species.name}" to species
        else entry.genus to DictionaryPage.Genus(entry.genus)
    }
    val label = buildAnnotatedString { withStyle(Italic) { append(name) } }
    androidx.compose.material3.TextButton({ links.page(page) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text(label) }
}

private fun List<SpeciesSummary>.matching(text: String) =
    filter { it.name.contains(text, ignoreCase = true) || it.everyday?.contains(text, ignoreCase = true) == true }

private fun SpeciesSummary.line(areas: GenusAreas?, text: DictionaryText) =
    listOfNotNull(everyday, areas?.of(name)?.let(text::areasShort)).joinToString(" · ")
