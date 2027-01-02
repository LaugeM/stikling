package app.stikling

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import app.stikling.guides.GuideScreen
import app.stikling.guides.GuidesScreen
import app.stikling.guides.HelpActions
import app.stikling.guides.HelpScreen
import app.stikling.guides.HelpTopicScreen
import app.stikling.guides.WhatsNewScreen
import app.stikling.problems.ProblemsRoute
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal class ReadingContext(
    val previous: MoreDestination?,
    val back: () -> Unit,
    val open: (MoreDestination) -> Unit,
    @StringRes private val rootBackLabel: Int = R.string.more,
    /** Opens a page that is in the More menu too, or null when this person can't use it. */
    val openEntry: (MoreEntry) -> (() -> Unit)?,
) {
    val backLabel @StringRes get() = when (previous) {
        null -> rootBackLabel
        MoreDestination.Settings -> R.string.settings
        GuidesPage -> R.string.guides_help_guides
        HelpPage, is HelpQueryPage -> R.string.guides_help_help
        WhatsNewPage -> R.string.guides_help_whats_new
        else -> R.string.back
    }

    fun page(address: String): Pair<Int, () -> Unit>? =
        appPage(address)?.let { entry -> openEntry(entry)?.let { entry.title to it } }

    val help = HelpActions(
        topic = { topic, entry -> open(HelpTopicPage(topic, entry)) },
        guide = { open(GuidePage(it)) },
        guides = { open(GuidesPage) },
        report = { open(MoreDestination.Report) },
        page = ::page,
        hub = { open(HelpPage) },
    )
}

@Serializable
internal data object GuidesPage : MoreDestination.ReadingPage {
    @Composable override fun Content(context: ReadingContext) =
        GuidesScreen(stringResource(context.backLabel), context.back) { context.open(GuidePage(it)) }
}

@Serializable
internal data class GuidePage(val id: String) : MoreDestination.ReadingPage {
    @Composable override fun Content(context: ReadingContext) =
        GuideScreen(id, stringResource(context.backLabel), context.back) { context.open(GuidePage(it)) }
}

@Serializable
internal data object HelpPage : MoreDestination.ReadingPage {
    @Composable override fun Content(context: ReadingContext) =
        HelpScreen(stringResource(context.backLabel), context.back, context.help)
}

/** Search Help directly with the words from the empty global search. */
@Serializable
internal data class HelpQueryPage(val query: String) : MoreDestination.ReadingPage {
    @Composable override fun Content(context: ReadingContext) =
        HelpScreen(stringResource(context.backLabel), context.back, context.help, initialQuery = query)
}

/** A Help or What's new link over Search: the usual pests screen, with Back to the same reading visit. */
@Serializable
internal data object SearchReadingPestsPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) =
        ProblemsRoute("", context.active, context.collection, context.back)
}

/** The questions of a topic, with the answer to [entry] open. */
@Serializable
internal data class HelpTopicPage(val topic: String, val entry: String? = null) : MoreDestination.ReadingPage {
    @Composable override fun Content(context: ReadingContext) =
        HelpTopicScreen(topic, entry, stringResource(context.backLabel), context.back, context.help)
}

@Serializable
internal data object WhatsNewPage : MoreDestination.ReadingPage {
    @Composable override fun Content(context: ReadingContext) =
        WhatsNewScreen(stringResource(context.backLabel), context.back) { address ->
            context.page(address)?.let { (title, open) -> stringResource(title) to open }
        }
}

/**
 * Keeps the search, the open answers and the place on a page while another page is open on top of it, and lets go of
 * them when the page is closed.
 */
internal class ReadingPages(private val holder: SaveableStateHolder, private val kept: List<String>, private val keep: (List<String>) -> Unit) {
    @Composable
    fun Show(stack: MoreStack, page: MoreDestination.ReadingPage, context: ReadingContext) {
        val depth = stack.depth
        val key = "$depth|" + Json.encodeToString(MoreDestination.serializer(), page)
        LaunchedEffect(key) { closeAfter(depth, key) }
        holder.SaveableStateProvider(key) { page.Content(context) }
    }

    /** The menu is shown, so every page is closed. */
    @Composable
    fun Close() = LaunchedEffect(Unit) { closeAfter(0, null) }

    private fun closeAfter(depth: Int, shown: String?) {
        val open = kept.filter { it != shown && it.substringBefore('|').toInt() < depth }
        for (closed in kept - open.toSet() - setOfNotNull(shown)) holder.removeState(closed)
        keep(open + listOfNotNull(shown))
    }
}

@Composable
internal fun rememberReadingPages(): ReadingPages {
    var kept by rememberSaveable { mutableStateOf(emptyList<String>()) }
    return ReadingPages(rememberSaveableStateHolder(), kept) { kept = it }
}
