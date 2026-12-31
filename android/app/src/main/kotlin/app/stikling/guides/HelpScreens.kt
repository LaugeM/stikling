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
                val hits = remember(help, query) { help.search(query) }
                Announced {
                    Muted(
                        if (hits.isEmpty()) stringResource(R.string.guides_help_search_nothing, query.trim())
                        else pluralStringResource(R.plurals.guides_help_search_found, hits.size, hits.size),
                    )
                }
                if (hits.isNotEmpty()) Panel {
                    for (hit in if (all) hits else hits.take(FirstHits)) {
                        PageRow(hit.entry.question, hit.topic.title) { actions.topic(hit.topic.id, hit.entry.id) }
                    }
                }
                if (!all && hits.size > FirstHits) OutlineButton(stringResource(R.string.guides_help_search_more), { all = true })
                QuietButton(stringResource(R.string.guides_help_search_clear), true, { query = "" })
            }
            Body(stringResource(R.string.guides_help_not_answered))
            OutlineButton(stringResource(R.string.more_report), actions.report)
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
            val here = HelpActions({ to, asked -> if (to == id && asked == entry) again++ else actions.topic(to, asked) },
                actions.guide, actions.guides, actions.report, actions.page)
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
