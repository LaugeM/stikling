package app.stikling.removed

import app.stikling.LocalMenuLabel
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.*
import app.stikling.R
import app.stikling.core.plants.PlantPicture
import app.stikling.core.tidy.*
import app.stikling.plantform.GuardForm
import app.stikling.plants.LocalPhoto
import app.stikling.plants.OpenPages
import app.stikling.problems.BackButton
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.Title

/** Like the web, this page restores with one explicit tap. There is no editable draft to discard. */
@Composable
internal fun RemovedScreen(view: CollectionView, back: () -> Unit) =
    RemovedScreen(view, LocalMenuLabel.current, back)

@Composable
internal fun RemovedScreen(view: CollectionView, parentTitle: Int, back: () -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val active = sync.active?.takeIf { it.space == view.space }
    if (active == null) { Loading(); return }
    RecordsPage(active) {
        val factory = remember(app) { viewModelFactory { initializer { RemovedViewModel(app) } } }
        val model: RemovedViewModel = viewModel(key = "removed|${active.space.owner.name}|${active.space.id}", factory = factory)
        val state = model.screen
        val resources = LocalResources.current
        val language = stringResource(R.string.today_language)
        val labels = remember(resources, language) { RemovedPageLabels(
            resources.getString(R.string.today_name_unknown_plant), resources.getString(R.string.today_name_unknown_plant),
            resources.getString(R.string.recently_removed_removed_note_no_text),
            { resources.getString(R.string.prop_det_photo_of, it) }) }
        LaunchedEffect(active, view.revision, labels) { state.load(active, labels) }
        val membership = sync.memberships.firstOrNull { it.id == active.collectionId && !it.gone }
        val denied = if (active.canEdit) null else membership?.let {
            val name = collectionName(it)
            if (it.ownerName.isNullOrBlank()) stringResource(R.string.tags_cant_change_here_no_owner, name)
            else stringResource(R.string.tags_cant_change_here, name, it.ownerName.orEmpty())
        } ?: stringResource(R.string.tags_cant_change_title)
        var detail by rememberSaveable { mutableStateOf(emptyList<String>()) }
        val page = state.page(active)
        val position = rememberKeptListState(view.space.id, ready = page != null && !state.failed(active))
        if (detail.isNotEmpty() && active.canEdit) {
            OpenPages(app, view, detail, R.string.recently_removed_removed_title) { detail = it }
        } else {
            val busy = state.busy(active)
            GuardForm("recently-removed", active.space.id, null, false, false, {}, saving = busy)
            BackHandler(enabled = busy) { /* The restore is atomic; don't leave during the commit. */ }
            RemovedContent(active.canEdit, page, state.failed(active), state.notice(active), busy,
                back, { state.load(active, labels) }, { state.restore(active, it, labels) },
                { row -> detail = listOf((if (row.openLink.startsWith("plants/")) "plant:" else "propagation:") +
                    row.openLink.substringAfter('/')) },
                { row -> LocalPhoto(app.media, active.space, row.item.photoId?.let { PlantPicture(it, null, null) },
                    row.title, Modifier.size(48.dp).clearAndSetSemantics {},
                    shape = if (row.item.kind == RemovedKind.Plant) androidx.compose.foundation.shape.CircleShape
                        else MaterialTheme.shapes.medium, inRow = true) }, denied, parentTitle, position)
        }
    }
}

@Composable
internal fun RemovedContent(
    allowed: Boolean, page: RemovedPage?, readError: Boolean, notice: RemovedNotice?, busy: Boolean,
    back: () -> Unit, retry: () -> Unit, restore: (RemovedPageRow) -> Unit, open: (RemovedPageRow) -> Unit,
    thumbnail: @Composable (RemovedPageRow) -> Unit = {}, denied: String? = null, parentTitle: Int = LocalMenuLabel.current,
    list: LazyListState = rememberLazyListState(),
) {
    val heading = Modifier.semantics { heading() }
    // A restore can start far down the list. Bring the result and its Open button into view.
    // Once: the notice is still there when the page has been covered and comes back.
    var shownNotice by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(notice, readError) {
        val next = notice?.let(System::identityHashCode)
        if (readError || next != null && next != shownNotice) list.scrollToItem(0)
        shownNotice = next
    }
    LazyColumn(Modifier.fillMaxSize().imePadding(), state = list, contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { BackButton(stringResource(parentTitle), back, !busy) }
        item { Title(stringResource(R.string.recently_removed_removed_title)) }
        if (!allowed) {
            item { NoticeText(denied ?: stringResource(R.string.tags_cant_change_title)) }
            return@LazyColumn
        }
        if (readError) item {
            Column { NoticeText(stringResource(R.string.rooms_try_later))
                OutlineButton(stringResource(R.string.plants_retry), retry, enabled = !busy) }
        }
        if (page == null) {
            if (!readError) item { Loading() }
            return@LazyColumn
        }
        if (notice != null) item {
            Column {
                when (notice) {
                    RemovedNotice.Failed -> NoticeText(stringResource(R.string.recently_removed_error,
                        stringResource(R.string.rooms_try_later)))
                    RemovedNotice.EarlierUnfinished -> NoticeText(stringResource(R.string.recently_removed_put_back_unfinished))
                    RemovedNotice.PhotoBusy -> NoticeText(stringResource(R.string.recently_removed_photo_busy))
                    RemovedNotice.Gone -> NoticeText(stringResource(R.string.recently_removed_put_back_failed))
                    is RemovedNotice.Done -> {
                        val row = notice.row
                        val (id, name) = when (row.item.kind) {
                            RemovedKind.Photo -> R.string.recently_removed_put_back_done_photo to row.ownerName
                            RemovedKind.Note -> R.string.recently_removed_put_back_done_note to row.ownerName
                            else -> R.string.recently_removed_put_back_done_plant to row.title
                        }
                        NoticeText(stringResource(id, name.orEmpty()))
                        if (notice.mediaPending) NoticeText(stringResource(R.string.recently_removed_put_back_finish))
                        OutlineButton(stringResource(R.string.recently_removed_put_back_open), { open(row) },
                            enabled = !busy)
                    }
                }
            }
        }
        item { Muted(stringResource(if (page.empty) R.string.recently_removed_removed_empty
            else R.string.recently_removed_removed_intro)) }
        for (group in page.sections) {
            item(key = "heading:${group.kind}") {
                val id = when (group.kind) {
                    RemovedKind.Plant -> R.string.problems_case_plants
                    RemovedKind.Propagation -> R.string.plant_form_month_cuttings
                    RemovedKind.Photo -> R.string.prop_photos
                    RemovedKind.Note -> R.string.wishes_wishlist_share_notes
                }
                Text("${stringResource(id)} (${group.rows.size})", heading, style = MaterialTheme.typography.titleLarge)
            }
            items(group.rows, key = { "${it.item.kind}:${it.item.id}" }) { row ->
                val ownerNotice = row.alsoPutsBack?.let { stringResource(R.string.recently_removed_removed_also_puts_back, it) }
                Panel {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        thumbnail(row)
                        Column(Modifier.weight(1f)) {
                            Text(row.title, style = MaterialTheme.typography.titleMedium)
                            row.noteOn?.let { Muted(stringResource(R.string.recently_removed_removed_note_on, it)) }
                            val days = when (row.daysAgo) {
                                0 -> stringResource(R.string.today_days_ago_today)
                                1 -> stringResource(R.string.today_days_ago_yesterday)
                                else -> stringResource(R.string.today_days_ago_many, row.daysAgo.toString())
                            }
                            Muted(stringResource(R.string.recently_removed_removed_when, days))
                            ownerNotice?.let { Muted(it) }
                        }
                    }
                    val label = stringResource(R.string.recently_removed_put_back_named, row.title)
                    OutlineButton(stringResource(R.string.recently_removed_put_back), { restore(row) },
                        Modifier.semantics { contentDescription = if (ownerNotice == null) label else "$label. $ownerNotice" },
                        enabled = !busy && !readError)
                }
            }
        }
        item { Muted(stringResource(R.string.recently_removed_removed_older)) }
        if (page.stripped > 0) item {
            Muted(pluralStringResource(R.plurals.recently_removed_elsewhere, page.stripped, page.stripped))
        }
    }
}

@Composable
private fun NoticeText(text: String) = Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
