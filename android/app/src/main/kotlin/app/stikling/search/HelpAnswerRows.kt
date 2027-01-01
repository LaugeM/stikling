package app.stikling.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.search.HelpAnswers
import app.stikling.guides.AppText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Null while this exact query is pending. A prior language's or prior query's answer must never be selectable. */
@Composable
internal fun rememberHelpMatches(query: String, language: String, canOpen: Boolean): HelpAnswers? {
    if (!canOpen || query.isBlank()) return HelpAnswers.Empty
    val app = LocalContext.current.applicationContext as StiklingApplication
    return key(query, language, app) {
        val matches by produceState<HelpAnswers?>(null) {
            val help = app.texts.get(AppText.Help, language)
            value = withContext(Dispatchers.Default) { help?.answers?.search(query) ?: HelpAnswers.Empty }
        }
        matches
    }
}

/** SearchPanel shows a topic shortcut, three individual answers and a way to the rest. */
internal fun LazyListScope.helpAnswerRows(
    matches: HelpAnswers, query: String, open: (String, String?) -> Unit, all: () -> Unit,
) {
    item(key = "help:heading") { SearchPageHeading(stringResource(R.string.search_answers_group)) }
    matches.topic?.let { topic ->
        item(key = "help:topic:" + topic.topicId) {
            AnswerRow({ open(topic.topicId, null) }) {
                Text(topic.topicTitle, style = MaterialTheme.typography.titleMedium)
                Text(topic.topicLead, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    items(matches.preview, key = { "help:answer:" + it.row.topicId + ":" + it.row.id }) { hit ->
        AnswerRow({ open(hit.row.topicId, hit.row.id) }) {
            Text(remember(hit) { markedSnippet(hit.row.question, hit.questionMarks()) }, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.search_answers_context, hit.row.topicTitle, hit.row.group),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val snippet = remember(hit) { hit.snippet() }
            if (snippet.text.isNotEmpty())
                Text(remember(snippet) { markedSnippet(snippet.text, snippet.ranges) }, style = MaterialTheme.typography.bodyMedium)
        }
    }
    item(key = "help:all") {
        val count = matches.hits.size
        OutlineButton(pluralStringResource(R.plurals.search_answers_all, count, query, count), all)
    }
}

private val HelpRowShape = RoundedCornerShape(12.dp)

@Composable
private fun AnswerRow(open: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(HelpRowShape).background(MaterialTheme.colorScheme.surface)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, HelpRowShape).clickable(role = Role.Button, onClick = open)
        .semantics(mergeDescendants = true) {}.heightIn(min = 48.dp).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) { content() }
}
