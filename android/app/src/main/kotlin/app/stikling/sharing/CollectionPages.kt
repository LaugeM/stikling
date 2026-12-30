package app.stikling.sharing

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.today.SubjectNames
import app.stikling.core.storage.RecordStore
import app.stikling.core.tags.TagPageRules
import app.stikling.core.sync.PhotoSize
import app.stikling.problems.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun PublicItem.matches(filter: PageFilter?) = !hidden && when (filter?.kind) {
    null -> true
    "Genus" -> genus != null && genus.equals(filter.value, true)
    "Tag" -> !propagation && tags.any { TagPageRules.same(it, filter.value) }
    "Swap" -> swap
    else -> false
}

@Composable
internal fun CollectionPages(
    store: RecordStore, active: ActiveRecords, language: String, pages: List<PublicPage>,
    open: (String) -> Unit, visibility: () -> Unit, publish: (PageFilter?) -> Unit,
) {
    val whole = stringResource(R.string.publish_whole)
    val swap = stringResource(R.string.publish_swap)
    val tag = stringResource(R.string.publish_tag)
    val genus = stringResource(R.string.publish_genus)
    fun label(filter: PageFilter?) = when (filter?.kind) {
        "Tag" -> "$tag · ${filter.value}"
        "Genus" -> "$genus · ${filter.value}"
        "Swap" -> swap
        else -> whole
    }
    for (page in pages) Panel {
        OpenRow(label(page.filter), { open(page.id) }, R.drawable.ic_note, false) {
            Muted(page.namedUrl ?: page.url)
        }
    }
    if (pages.none { it.filter == null }) Muted(stringResource(R.string.publish_no_whole))
    if (!active.canEdit) return
    SecondaryButton(stringResource(R.string.publish_visibility), true, visibility)
    val app = LocalContext.current.applicationContext as StiklingApplication
    val revision by app.collectionView.collectAsState()
    // The list from before a sync stays until the new one is read, so the form below never starts over.
    var items by remember { mutableStateOf<List<PublicItem>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(revision) {
        try {
            items = withContext(Dispatchers.Default) { publicItems(store, active, language, SubjectNames(app.resources)) }
            failed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            items = null
            failed = true
        }
    }
    val options = buildList {
        if (pages.none { it.filter == null }) add("All" to whole)
        add("Genus" to genus)
        add("Tag" to tag)
        add("Swap" to swap)
    }
    var chosen by rememberSaveable { mutableStateOf(options.first().first) }
    val kind = chosen.takeIf { choice -> options.any { it.first == choice } } ?: options.first().first
    // A choice that is gone stays gone. The whole collection must not be picked again by itself.
    LaunchedEffect(kind) { chosen = kind }
    var value by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }
    if (failed) ErrorLine(stringResource(R.string.publish_preview_error))
    val all = items ?: return
    Heading(stringResource(R.string.publish_new))
    Chips(options, { it == kind }, { chosen = it; value = ""; confirm = false })
    val filterValue = if (kind == "Tag") TagPageRules.clean(value).orEmpty() else value.trim()
    fun sameValue(a: String?, b: String?) = if (kind == "Tag") TagPageRules.same(a, b) else a.equals(b, true)
    if (kind == "Tag" || kind == "Genus") {
        val choices = remember(all, kind) {
            (if (kind == "Tag") all.flatMap { it.tags }.mapNotNull(TagPageRules::clean) else all.mapNotNull { it.genus })
                .filter { it.isNotBlank() && it.length <= 100 }.distinctBy { it.lowercase() }.sorted()
        }
        Field(if (kind == "Tag") tag else genus, value, { value = it; confirm = false })
        Chips(choices.filter { it.contains(filterValue, true) }.take(12).map { it to it },
            { if (kind == "Tag") sameValue(it, filterValue) else it == value }, { value = it; confirm = false })
        if (choices.none { sameValue(it, filterValue) }) return
    }
    val filter = if (kind == "All") null else PageFilter(kind, filterValue.takeIf { kind != "Swap" })
    val existing = pages.find { it.filter?.kind == filter?.kind && sameValue(it.filter?.value, filter?.value) }
    if (existing != null) {
        SecondaryButton(label(filter), true, { open(existing.id) })
        return
    }
    val preview = remember(all, filter) { all.filter { it.matches(filter) } }
    Heading(stringResource(R.string.publish_preview, preview.size))
    Muted(stringResource(R.string.publish_preview_hint))
    var limit by remember(filter) { mutableIntStateOf(12) }
    for (item in preview.take(limit)) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val photo = item.photoIds.firstOrNull()
        if (photo != null) {
            val cover by produceState<ImageBitmap?>(null, photo, revision) {
                this.value = null
                try {
                    this.value = app.photoCache.decodeMedia(app.media, active.space, photo, PhotoSize.Thumbnail, 256)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A thumbnail may still be waiting for sync.
                }
            }
            cover?.let { Image(it, null, Modifier.size(72.dp), contentScale = ContentScale.Crop) }
        }
        Body(item.name)
    }
    if (preview.size > limit) SecondaryButton(stringResource(R.string.more), true, { limit += 24 })
    PrimaryButton(stringResource(R.string.publish_on), true, { confirm = true })
    if (confirm) Confirm(label(filter) + "\n" + stringResource(R.string.publish_warning), stringResource(R.string.publish_on),
        { confirm = false; publish(filter) }, { confirm = false })
}
