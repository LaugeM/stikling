package app.stikling.guides

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.HelpFeedback
import app.stikling.Announced
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.problems.BackButton
import app.stikling.problems.Body
import app.stikling.problems.Buttons
import app.stikling.problems.Field
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Page
import app.stikling.problems.Panel
import app.stikling.problems.QuietButton
import app.stikling.problems.Title
import app.stikling.rooms.LinkButton

/** What Help opens. */
internal class HelpActions(
    /** A topic, with the answer to a question in it open. */
    val topic: (topic: String, entry: String?) -> Unit,
    val guide: (String) -> Unit,
    val guides: () -> Unit,
    val report: () -> Unit,
    /** The name of the page with this address on the web and a way to it, or null when this person can't use it. */
    val page: (String) -> Pair<Int, () -> Unit>?,
    val hub: (() -> Unit)? = null,
)

/** A search that covers most of the answers says little, so it starts with the best of them. */
private const val FirstHits = 12

@Composable
internal fun HelpScreen(backLabel: String, back: () -> Unit, actions: HelpActions, initialQuery: String = "") {
    var query by rememberSaveable(initialQuery) { mutableStateOf(initialQuery) }
    var all by rememberSaveable { mutableStateOf(false) }
    val top = @Composable {
        BackButton(backLabel, back)
        Title(stringResource(R.string.guides_help_help))
    }
    WithText(AppText.Help, top) { help ->
        Page {
            top()
            Muted(stringResource(R.string.guides_help_help_intro))
            Field(stringResource(R.string.guides_help_search), query, { query = it; all = false })
            if (query.isBlank()) Topics(help, actions)
            else {
                HelpTopicLinks(help, null, actions)
                HelpHits(help, query, all, { all = true }, { query = "" }, actions)
            }
            Body(stringResource(R.string.guides_help_not_answered))
            OutlineButton(stringResource(R.string.more_report), actions.report)
            if (query.isBlank()) HelpFeedback(R.string.help_write_button)
        }
    }
}

@Composable
private fun HelpHits(help: HelpText, query: String, all: Boolean, showAll: () -> Unit,
                     clear: () -> Unit, actions: HelpActions) {
    val matches = remember(help, query) { help.answers.search(query) }
    val show = @Composable { shelf: GuideShelf? ->
        val guides = remember(shelf, query) {
            app.stikling.core.search.matchGuides(query, shelf?.groups.orEmpty().flatMap { it.guides }.map {
                app.stikling.core.search.GuideHit(it.id, it.title, it.row)
            })
        }
        HelpResultList(matches, guides, query, all, showAll, clear, actions)
    }
    // A missing guide asset must not suppress working question results, Clear or contact.
    WhenRead(AppText.Guides, waiting = { state -> show(null); state() }, content = { show(it) })
}

@Composable
private fun HelpResultList(matches: app.stikling.core.search.HelpAnswers, guides: List<app.stikling.core.search.GuideHit>,
    query: String, all: Boolean, showAll: () -> Unit, clear: () -> Unit, actions: HelpActions) {
    val empty = matches.isEmpty && guides.isEmpty()
    if (empty || matches.hits.isNotEmpty()) Announced {
        Muted(if (empty) stringResource(R.string.guides_help_search_nothing, query.trim())
            else pluralStringResource(R.plurals.guides_help_search_found, matches.hits.size, matches.hits.size))
    }
    if (matches.matchingTopics.isNotEmpty()) Panel {
        for (topic in matches.matchingTopics) PageRow(topic.topicTitle, topic.topicLead) { actions.topic(topic.topicId, null) }
    }
    fun open(hit: app.stikling.core.search.FoundAnswer) = actions.topic(hit.row.topicId, hit.row.id)
    val strong = matches.hits.take(matches.strongCount)
    if (strong.isNotEmpty()) Panel {
        for (hit in if (all) strong else strong.take(FirstHits)) {
            PageRow(hit.row.question, listOf(hit.row.topicTitle, hit.row.group).joinToString(" · ")) { open(hit) }
            val snip = hit.snippet()
            if (snip.text.isNotBlank()) Muted(snip.text)
        }
    }
    if (!all && strong.size > FirstHits) OutlineButton(stringResource(R.string.guides_help_search_more), showAll)
    val weak = matches.hits.drop(matches.strongCount)
    if (weak.isNotEmpty()) {
        var unfolded by rememberSaveable(query) { mutableStateOf(strong.isEmpty()) }
        val label = stringResource(if (weak.size == 1) R.string.help_weak_one else R.string.help_weak_other, weak.size)
        OutlineButton(label, { unfolded = !unfolded })
        if (unfolded) Panel { for (hit in weak) PageRow(hit.row.question, hit.row.topicTitle) { open(hit) } }
    }
    if (guides.isNotEmpty()) {
        Heading(stringResource(R.string.guides_help_guides))
        Panel { for (g in guides) PageRow(g.title, g.row) { actions.guide(g.id) } }
    }
    QuietButton(stringResource(R.string.guides_help_search_clear), true, clear)
    if (empty) {
        OutlineButton(stringResource(R.string.help_browse_topics), { clear(); actions.hub?.invoke() })
        HelpFeedback(R.string.help_write_button)
    }
}

/** One native topic picker replaces the desktop sidebar without using screen width. */
@Composable
private fun HelpTopicLinks(help: HelpText, current: String?, actions: HelpActions) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        OutlineButton(stringResource(R.string.help_topics_nav), { expanded = true })
        androidx.compose.material3.DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            actions.hub?.let { openHub ->
                androidx.compose.material3.DropdownMenuItem(text = { Text(stringResource(R.string.help_all_topics)) },
                    onClick = { expanded = false; openHub() })
            }
            for (topic in help.topics) androidx.compose.material3.DropdownMenuItem(
                text = { Text(topic.title) }, enabled = topic.id != current,
                onClick = { expanded = false; actions.topic(topic.id, null) },
            )
        }
    }
}

@Composable
private fun Topics(help: HelpText, actions: HelpActions) {
    Heading(stringResource(R.string.guides_help_start_here))
    Questions(help.topics.flatMap { it.entries }.filter { it.essential }, help, actions, null)
    for ((band, topics) in help.topics.groupBy { it.band }.toSortedMap()) {
        Heading(stringResource(when (band) {
            HelpBand.StartAndData -> R.string.guides_help_band_start
            HelpBand.Everyday -> R.string.guides_help_band_everyday
            HelpBand.PropagationAndPests -> R.string.guides_help_band_propagation
            HelpBand.More -> R.string.guides_help_band_more
        }))
        Panel { for (topic in topics) PageRow(topic.title, topic.lead) { actions.topic(topic.id, null) } }
    }
    Heading(stringResource(R.string.guides_help_guides))
    WhenRead(AppText.Guides, waiting = { state -> state() }) { shelf ->
        Panel { for (id in listOf("taking-a-cutting", "semi-hydro", "checking-for-pests", "mixing-soil")) {
            shelf.guide(id)?.let { guide -> PageRow(guide.title, guide.row) { actions.guide(id) } }
        } }
    }
    Panel { PageRow(stringResource(R.string.guides_help_all_guides), stringResource(R.string.guides_help_guides_intro), actions.guides) }
}

/** The questions of one topic. [entry] is the one that was asked for, which is open when the page opens. */
@Composable
internal fun HelpTopicScreen(id: String, entry: String?, backLabel: String, back: () -> Unit, actions: HelpActions) {
    val top = @Composable { BackButton(backLabel, back) }
    WithText(AppText.Help, top) { help ->
        Page {
            top()
            val topic = help.topic(id)
            if (topic == null) {
                // Only a page saved by another version of the app can ask for one that isn't there
                Body(stringResource(R.string.guides_help_gone))
                return@Page
            }
            Title(topic.title)
            Muted(topic.lead)
            // A related question can be the one the page was opened at. Opening the same page again would do nothing.
            var again by remember { mutableIntStateOf(0) }
            var query by rememberSaveable(id) { mutableStateOf("") }
            var all by rememberSaveable(id) { mutableStateOf(false) }
            val here = HelpActions({ to, asked ->
                if (to == id && asked == entry) { query = ""; all = false; again++ }
                else actions.topic(to, asked)
            }, actions.guide, actions.guides, actions.report, actions.page, actions.hub)
            Field(stringResource(R.string.guides_help_search), query, { query = it; all = false })
            HelpTopicLinks(help, id.takeIf { query.isBlank() }, actions)
            if (query.isNotBlank()) {
                HelpHits(help, query, all, { all = true }, { query = "" }, here)
                return@Page
            }
            for (group in topic.groups) {
                Heading(group.title)
                Questions(group.entries, help, here, entry, again)
            }
        }
    }
}

@Composable
private fun Questions(entries: List<HelpEntry>, help: HelpText, actions: HelpActions, asked: String?, again: Int = 0) {
    Panel { for (entry in entries) Question(entry, help, actions, asked == entry.id, if (asked == entry.id) again else 0) }
}

/** A question that folds out into its answer. */
@Composable
private fun Question(entry: HelpEntry, help: HelpText, actions: HelpActions, asked: Boolean, again: Int) {
    var open by rememberSaveable(entry.id) { mutableStateOf(asked) }
    // Someone who comes back to the page is where they left it, so this is only done once
    var brought by rememberSaveable(entry.id) { mutableStateOf(!asked) }
    val place = remember { BringIntoViewRequester() }
    LaunchedEffect(Unit) {
        if (!brought) {
            withFrameNanos {}
            place.bringIntoView()
            brought = true
        }
    }
    LaunchedEffect(again) {
        if (again > 0) {
            open = true
            withFrameNanos {}
            place.bringIntoView()
        }
    }
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(place), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }
                .semantics(mergeDescendants = true) {
                    heading()
                    if (open) collapse { open = false; true } else expand { open = true; true }
                }.heightIn(min = 48.dp).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(entry.question, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface)
            Icon(painterResource(R.drawable.ic_chevron_down), contentDescription = null,
                Modifier.size(18.dp).rotate(if (open) 180f else 0f), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open) Answer(entry, help, actions)
    }
}

@Composable
private fun Answer(entry: HelpEntry, help: HelpText, actions: HelpActions) {
    Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (paragraph in entry.answer) HtmlText(paragraph)
        val opens = entry.opens.mapNotNull(actions.page)
        if (opens.isNotEmpty()) Buttons {
            for ((title, open) in opens) OutlineButton(stringResource(R.string.guides_help_open_page, stringResource(title)), open)
        }
        if (entry.guides.isNotEmpty()) GuideLinks(entry.guides, actions.guide)
        val related = entry.related.mapNotNull { id -> help.topicOf(id)?.let { topic -> topic to checkNotNull(help.entry(id)) } }
        if (related.isNotEmpty()) Column {
            Muted(stringResource(R.string.guides_help_related))
            for ((topic, question) in related) LinkButton(question.question, { actions.topic(topic.id, question.id) })
        }
        HelpFeedback(R.string.help_write_link, entry.question)
    }
}

/** The titles are in the guides' own file, which is read when an answer points at one. */
@Composable
private fun GuideLinks(ids: List<String>, open: (String) -> Unit) = WhenRead(AppText.Guides, waiting = {}) { shelf ->
    Column {
        Muted(stringResource(R.string.guides_help_guides))
        for (guide in ids.mapNotNull(shelf::guide)) LinkButton(guide.title, { open(guide.id) })
    }
}
