package app.stikling.guides

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.guides.CareGuide
import app.stikling.core.model.GrowingMedium
import app.stikling.displayFormats
import app.stikling.problems.BackButton
import app.stikling.problems.Body
import app.stikling.problems.Chips
import app.stikling.problems.Heading
import app.stikling.problems.Label
import app.stikling.problems.Muted
import app.stikling.problems.Page
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import app.stikling.rooms.LinkButton
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.toJavaLocalDate

/** Every guide, and pages on other sites for what the guides leave out. */
@Composable
internal fun GuidesScreen(backLabel: String, back: () -> Unit, open: (String) -> Unit) {
    val context = LocalContext.current
    val top = @Composable {
        BackButton(backLabel, back)
        Title(stringResource(R.string.guides_help_guides))
    }
    WithText(AppText.Guides, top) { shelf ->
        Page {
            top()
            Muted(stringResource(R.string.guides_help_guides_intro))
            for (group in shelf.groups) {
                Heading(group.title)
                Panel { for (guide in group.guides) PageRow(guide.title, guide.row) { open(guide.id) } }
            }
            Heading(stringResource(R.string.guides_help_other_sites))
            Muted(stringResource(R.string.guides_help_other_sites_intro))
            for (group in shelf.outside) {
                Label(group.title, Modifier.semantics { heading() })
                Panel { for (page in group.pages) OutsideLink(page.title, page.text, page.site) { openInBrowser(context, page.url) } }
            }
        }
    }
}

@Composable
internal fun GuideScreen(id: String, backLabel: String, back: () -> Unit, open: (String) -> Unit) {
    val top = @Composable { BackButton(backLabel, back) }
    WithText(AppText.Guides, top) { shelf ->
        Page {
            top()
            when (val guide = shelf.guide(id)) {
                // Only a page saved by another version of the app can ask for one that isn't there
                null -> Body(stringResource(R.string.guides_help_gone))
                else -> GuideText(guide, shelf, open = open)
            }
        }
    }
}

/** A guide from its title to its sources, for a page or a sheet. [tracked] follows a plant, when the guide was opened from one. */
@Composable
internal fun GuideText(guide: Guide, shelf: GuideShelf, medium: GrowingMedium? = null, tracked: TrackedPlant? = null, open: (String) -> Unit) = key(guide.id) {
    val context = LocalContext.current
    Title(guide.title)
    Body(guide.lead)
    guide.where?.let {
        Heading(stringResource(R.string.guides_help_where_from))
        Muted(it)
    }
    val startMethod = CareGuide.entries.find { it.id == guide.id }?.startMethod(medium)
    Blocks(guide.blocks, shelf, startMethod, tracked, open)
    if (guide.sources.isNotEmpty()) {
        Heading(stringResource(R.string.guides_help_written_from))
        for (source in guide.sources) OutsideLink(source.title, null, source.publisher) { openInBrowser(context, source.url) }
    }
}

@Composable
private fun Blocks(blocks: List<GuideBlock>, shelf: GuideShelf, startMethod: String?, tracked: TrackedPlant?, open: (String) -> Unit) {
    val trackTitle = stringResource(R.string.guides_track_heading)
    for (block in blocks) when (block) {
        is GuideBlock.Paragraph -> Body(block.text)
        is GuideBlock.Section -> if (block.title == trackTitle) TrackBlock(block, tracked, shelf, startMethod, open)
        else {
            Heading(block.title)
            Blocks(block.blocks, shelf, startMethod, tracked, open)
        }
        is GuideBlock.Points -> Points(block)
        is GuideBlock.Field -> Named(block.label, block.text)
        is GuideBlock.Table -> Panel { for (row in block.rows) Named(row.name, row.text) }
        is GuideBlock.Links -> Column {
            block.text?.let { Muted(it) }
            for (row in block.rows) shelf.guide(row.guide)?.let { guide ->
                if (row.text == null) LinkButton(guide.title, { open(guide.id) })
                else PageRow(guide.title, row.text) { open(guide.id) }
            }
        }
        is GuideBlock.Photos -> for (photo in block.photos) Photo(photo)
        is GuideBlock.Methods -> Methods(block, shelf, startMethod, tracked, open)
    }
}

/**
 * The end of the semi-hydro guide. Opened from a plant it follows that plant: it says when the move began, or starts
 * tracking it. Without a plant, and for someone who can't start the move, it says where tracking is started.
 */
@Composable
private fun TrackBlock(block: GuideBlock.Section, tracked: TrackedPlant?, shelf: GuideShelf, startMethod: String?, open: (String) -> Unit) {
    if (tracked == null) {
        Heading(block.title)
        Blocks(block.blocks, shelf, startMethod, tracked, open)
        return
    }
    if (tracked.settled) return
    val since = tracked.since
    val start = tracked.start
    if (since == null && start == null) return
    Heading(block.title)
    if (since != null) {
        val resources = LocalResources.current
        val locale = resources.configuration.locales[0]
        val day = remember(since, locale) { displayFormats.date(resources.getString(R.string.today_format_date), locale).format(since.toJavaLocalDate()) }
        Body(stringResource(R.string.guides_track_moving, tracked.name, day))
        tracked.page?.let { page -> LinkButton(stringResource(R.string.guides_track_moving_link), page) }
    } else if (start != null) PrimaryButton(stringResource(R.string.guides_track_start, tracked.name), true, start)
}

@Composable
private fun Points(block: GuideBlock.Points) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        block.items.forEachIndexed { index, item ->
            Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (block.numbered) "${index + 1}." else "•", style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary)
                Body(item, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Named(name: String, text: String) {
    Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Label(name)
        Body(text)
    }
}

/** A known medium picks the opening method; after that the person chooses. None is marked as best. */
@Composable
private fun Methods(block: GuideBlock.Methods, shelf: GuideShelf, startMethod: String?, tracked: TrackedPlant?, open: (String) -> Unit) {
    var picked by rememberSaveable { mutableStateOf(block.methods.find { it.id == startMethod }?.id ?: block.methods.first().id) }
    val method = block.methods.find { it.id == picked } ?: block.methods.first()
    Heading(block.label)
    block.note?.let { Muted(it) }
    Chips(block.methods.map { it.id to it.title }, { it == method.id }, { picked = it })
    Panel {
        Text(method.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface)
        method.detail?.let { Muted(it) }
        Blocks(method.blocks, shelf, startMethod, tracked, open)
    }
}

@Composable
private fun Photo(photo: GuidePhoto) {
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(null, photo.file) {
        value = withContext(Dispatchers.IO) {
            try {
                context.assets.open("guide-photos/${photo.file}").use(BitmapFactory::decodeStream)?.asImageBitmap()
            } catch (_: IOException) {
                null
            }
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // The room is there before the photo is, so the text under it doesn't move
        Box(
            Modifier.fillMaxWidth().aspectRatio(photo.width.toFloat() / photo.height).clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            // The caption says what it shows, so a screen reader doesn't need it twice
            image?.let { Image(it, contentDescription = null, Modifier.fillMaxSize()) }
        }
        Body(photo.caption)
        LinkButton(stringResource(R.string.guides_help_photo_by, photo.author), { openInBrowser(context, photo.source) })
        LinkButton(stringResource(R.string.guides_help_licence, photo.licence), { openInBrowser(context, photo.licenceUrl) })
    }
}

@Composable
private fun OutsideLink(title: String, text: String?, site: String, onClick: () -> Unit) {
    Column {
        LinkButton(title, onClick)
        text?.let { Body(it) }
        Muted(site)
    }
}
