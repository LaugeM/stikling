package app.stikling.mentions

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.timeline.*
import app.stikling.core.today.Mentions
import app.stikling.pots.PotsText
import app.stikling.problems.ProblemWords
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject

/** Scoped to one visit, record space, revision and language. Never writes or needs a connection. */
internal class MentionSource(
    val language: String, val choices: suspend () -> List<MentionChoice>,
    val profile: suspend (List<JsonObject>) -> MentionProfile,
)
internal val LocalMentionSource = compositionLocalOf<MentionSource?> { null }

@Composable
internal fun rememberMentionSource(app: StiklingApplication, view: CollectionView, own: String): MentionSource {
    val language = stringResource(R.string.today_language)
    val res = LocalResources.current
    return remember(app, view, own, language, res) {
        val pots = PotsText(res, language == "da", false)
        suspend fun reader() = MentionReader(app.records.open(), view.space, TimeZone.currentSystemDefault(), language, pots::generatedName)
        MentionSource(language, choices = { reader().choices(own) }, profile = { reader().profile(own, it) })
    }
}

private data class Links(val profile: MentionProfile, val pots: Boolean, val open: (String) -> Unit, val retry: (() -> Unit)?)
private val LocalLinks = compositionLocalOf<Links?> { null }
private val MentionTarget.route get() = when (kind) {
    SubjectType.Plant -> "plant:$id"
    SubjectType.Propagation -> "propagation:$id"
    SubjectType.Pot -> "pot:$id"
    else -> error("Not a mention")
}

/** Without a [source] the notes stay plain text. */
@Composable
internal fun WithNoteLinks(
    source: MentionSource?, references: List<JsonObject>, pots: Boolean, open: (String) -> Unit,
    content: @Composable () -> Unit,
) {
    if (source == null) {
        content()
        return
    }
    var attempt by remember(source, references) { mutableIntStateOf(0) }
    var result by remember(source, references) { mutableStateOf<Result<MentionProfile>?>(null) }
    LaunchedEffect(source, references, attempt) {
        result = try { Result.success(withContext(Dispatchers.IO) { source.profile(references) }) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }
    val links = Links(result?.getOrNull() ?: MentionProfile(), pots, open,
        if (result?.isFailure == true) ({ attempt++ }) else null)
    CompositionLocalProvider(LocalLinks provides links, LocalMentionSource provides source, content = content)
}

/** The saved text stays intact. Only real, accessible targets get a link; plain @words are never resolved by name. */
@Composable
internal fun LinkedNote(text: String, stored: List<JsonObject>) {
    val links = LocalLinks.current
    if (links == null || stored.isEmpty()) { Text(text); return }
    val colors = MaterialTheme.colorScheme
    val currentOpen by rememberUpdatedState(links.open)
    val body = remember(text, stored, links.profile.live, links.pots, colors.onPrimaryContainer) {
        val styles = TextLinkStyles(style = SpanStyle(color = colors.onPrimaryContainer, textDecoration = TextDecoration.Underline))
        buildAnnotatedString {
            append(text)
            for ((range, target) in Mentions.links(text, stored)) {
                if (target !in links.profile.live || target.kind == SubjectType.Pot && !links.pots) continue
                addLink(LinkAnnotation.Clickable(target.route, styles) { currentOpen(target.route) }, range.first, range.last + 1)
            }
        }
    }
    Text(body)
}

/** One lazy item per backlink, just like the diary, including at the largest text size. */
@Composable
internal fun mentionedInRows(): LazyListScope.() -> Unit {
    val links = LocalLinks.current ?: return {}
    val res = LocalResources.current
    val words = remember(res, stringResource(R.string.today_language)) { ProblemWords(res) }
    return {
        links.retry?.let { retry -> item(key = "mentioned-retry") {
            TextButton(retry) { Text(stringResource(R.string.plants_retry)) }
        } }
        if (links.profile.notes.isNotEmpty()) item(key = "mentioned-in") {
            Text(stringResource(R.string.note_mention_heading), Modifier.padding(top = 12.dp).semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
        }
        items(links.profile.notes, key = { "mention-${it.pest != null}-${it.entryId}" }) { note ->
            val label = note.source?.name ?: stringResource(R.string.note_mention_case, words.pest(checkNotNull(note.pest)))
            Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) {
                links.open(note.source?.target?.route ?: "mapcase:${note.sourceId}")
            }.padding(vertical = 8.dp), verticalArrangement = Arrangement.Center) {
                Text(words.date(note.day) + " · " + label, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(note.snippet)
            }
        }
    }
}
