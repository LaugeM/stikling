package app.stikling.plants

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.R
import app.stikling.StiklingApplication
import androidx.core.view.WindowCompat
import app.stikling.core.photos.*
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.RecordKey
import app.stikling.core.sync.CollectionRole
import app.stikling.core.timeline.*
import app.stikling.core.today.WriteContext
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone

private enum class Tool { View, Compare, Caption, Frame, Marks, Delete, Move, Cover }

@Composable
internal fun PhotoViewer(
    row: List<PlantPicture>, start: String, name: String, text: DiaryText, photos: PagePhotos,
    reference: String? = null, owner: RecordKey? = null, onPage: (String) -> Unit = {},
    readOnlyMarks: (suspend (String) -> List<PhotoMark>)? = null, close: () -> Unit,
) {
    if (row.isEmpty() && owner == null) return
    val app = LocalContext.current.applicationContext as? StiklingApplication
    val active = app?.sync?.state?.collectAsStateWithLifecycle()?.value?.active?.takeIf { it.space == owner?.space }
    val revision = app?.collectionView?.collectAsStateWithLifecycle()?.value?.revision
    val pager = rememberPagerState(row.indexOfFirst { it.id == start }.coerceAtLeast(0)) { row.size }
    val scope = rememberCoroutineScope()
    val language = stringResource(R.string.today_language)
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var tool by rememberSaveable { mutableStateOf(Tool.View) }
    var draft by rememberSaveable { mutableStateOf("") }
    var expected by rememberSaveable { mutableStateOf("") }
    // On a page with an owner the photo can be deleted or moved elsewhere while it is open
    val picture = if (editing != null) row.find { it.id == editing }
        else if (owner != null && row.none { it.id == start }) null else row.getOrNull(pager.currentPage)
    if (picture == null) {
        // What was written about it stays until the person has seen it can't be saved
        if (editing != null && tool == Tool.Caption && draft.trim() != expected.trim()) LostCaption(draft, close)
        else LaunchedEffect(editing, start) { close() }
        return
    }
    val id = picture.id
    LaunchedEffect(id) { onPage(id) }
    // A dialog has its own saved state registry. Keep drafts with the profile while its records reload.
    val tools = rememberSaveableStateHolder()
    var toReferences by rememberSaveable { mutableStateOf(false) }
    // Hidden marks stay hidden on the next photo too, until the viewer closes or a mark is changed.
    var showMarks by rememberSaveable { mutableStateOf(true) }
    var removing by rememberSaveable { mutableStateOf(false) }
    var conflict by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember(id) { mutableStateOf(false) }
    var album by remember(owner, active) { mutableStateOf<PhotoAlbum?>(null) }
    var details by remember(id, active) { mutableStateOf<PhotoDetails?>(null) }
    var guestMarks by remember(id, photos.space) { mutableStateOf(emptyList<PhotoMark>()) }
    LaunchedEffect(id, photos.space, revision, readOnlyMarks) {
        if (owner == null && readOnlyMarks != null) {
            try {
                guestMarks = withContext(Dispatchers.Default) { readOnlyMarks(id) }
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                guestMarks = emptyList()
                failed = true
            }
        }
    }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(owner, active, id, revision, reload) {
        if (app == null || owner == null || active == null) return@LaunchedEffect
        try {
            val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
            val source = PhotoAlbum(app.records.open(), owner, role, active.personId)
            val read = withContext(Dispatchers.Default) { source.details(id) }
            album = source
            details = read
            failed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            details = null
            failed = true
        }
    }
    fun open(next: Tool, version: String = details?.version.orEmpty()) {
        if (next == Tool.Move) toReferences = reference == null
        if (next == Tool.Caption) draft = details?.description.orEmpty()
        if (next == Tool.View) tools.removeState(tool.name)
        editing = id.takeUnless { next == Tool.View }
        expected = version
        failed = false
        conflict = null
        tool = next
    }
    fun back() {
        if (busy) return
        if (tool == Tool.View) close() else open(Tool.View)
    }
    fun save(action: PhotoAction, version: String = expected) {
        val source = album ?: return
        if (busy || app == null || active == null) return
        busy = true
        failed = false
        val remove = action is PhotoAction.Adjust && action.points == null
        val stamp = conflict?.takeIf { removing == remove } ?: version
        conflict = null
        scope.launch {
            try {
                withContext(Dispatchers.Default + NonCancellable) {
                    source.save(id, action, stamp, WriteContext(active.space, Clock.System.now(),
                        TimeZone.currentSystemDefault(), active.personId) { Uuid.random().toString() }, language == "da") {
                        app.sync.state.value.active == active
                    }
                    app.sync.localWrite(active)
                }
                if (action is PhotoAction.Draw || action is PhotoAction.Adjust) showMarks = true
                if (action == PhotoAction.Delete || action is PhotoAction.Move) close() else {
                    reload++
                    open(Tool.View)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PhotoChanged) {
                removing = remove
                conflict = e.version
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    Dialog(::back, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ReadableSystemBars(MaterialTheme.colorScheme.background)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    val count = if (row.size > 1) stringResource(R.string.plant_page_photo_count,
                        (row.indexOf(picture) + 1).toString(), row.size.toString()) else null
                    Meta(listOfNotNull(reference, count).joinToString(" · "), Modifier.weight(1f))
                    IconButton(onClick = ::back, enabled = !busy) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.plant_page_photo_close))
                    }
                }
                val info = details
                val editor = active?.canEdit == true
                val own = reference == null
                val marks = if (owner == null) guestMarks else info?.marks.orEmpty()
                if (failed || conflict != null) Text(stringResource(if (failed) R.string.viewer_failed else R.string.viewer_newer),
                    Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error)
                val confirm = if (conflict == null) R.string.viewer_save else R.string.viewer_overwrite
                when (tool) {
                    Tool.Compare -> tools.SaveableStateProvider(tool.name) {
                        ComparePhotos(row, id, photos, name, text)
                    }
                    Tool.Frame -> if (info != null) tools.SaveableStateProvider(tool.name) {
                        FramePhoto(picture, name, photos, info.frame, info.aspect, !busy && info.canChange, confirm) {
                            save(PhotoAction.Frame(it))
                        }
                    }
                    Tool.Marks -> if (info != null) tools.SaveableStateProvider(tool.name) {
                        MarkPhoto(picture, name, photos, marks, !busy && editor, confirm,
                            { conflict = null }, conflict != null && removing, ::save)
                    }
                    else -> {
                        if (tool == Tool.View) {
                            HorizontalPager(pager, Modifier.weight(1f), key = { row[it].id }) { index ->
                                val item = row[index]
                                photos.Show(item, name, Modifier.fillMaxSize(), large = true, crop = false,
                                    shape = RectangleShape, reference = reference, fitted = {
                                        if (item.id == id && showMarks) MarkLayer(marks)
                                    })
                            }
                        } else photos.Show(picture, name, Modifier.fillMaxWidth().weight(1f), large = true, crop = false)
                        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 6.dp)) {
                            if (tool == Tool.View) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    fun turn(by: Int) = scope.launch { pager.animateScrollToPage((pager.currentPage + by).coerceIn(row.indices)) }
                                    if (row.size > 1) StepButton(false, pager.currentPage > 0) { turn(-1) }
                                    Text(photos.caption(picture, text), Modifier.weight(1f).padding(horizontal = 8.dp))
                                    if (row.size > 1) StepButton(true, pager.currentPage < row.lastIndex) { turn(1) }
                                }
                                FlowRow {
                                    if (own && row.size > 1 && owner != null) ViewerButton(R.string.viewer_compare) { open(Tool.Compare) }
                                    if (editor && own && info != null) {
                                        if (info.cover == id) Text(stringResource(R.string.viewer_cover), Modifier.padding(12.dp))
                                        else ViewerButton(R.string.viewer_choose) { open(Tool.Cover, info.cover.orEmpty()) }
                                    }
                                    if (info?.canChange == true) {
                                        ViewerButton(R.string.viewer_caption) { open(Tool.Caption, info.description.orEmpty()) }
                                        ViewerButton(R.string.viewer_frame) { open(Tool.Frame, info.frame.toString()) }
                                    }
                                    if (marks.isNotEmpty()) ViewerButton(if (showMarks) R.string.viewer_hide else R.string.viewer_show) {
                                        showMarks = !showMarks
                                    }
                                    if (editor && info != null) ViewerButton(R.string.viewer_mark) { open(Tool.Marks) }
                                    if (info?.canRemove == true && info.reference == !own) {
                                        ViewerButton(if (own) R.string.viewer_reference else R.string.viewer_history) { open(Tool.Move) }
                                        ViewerButton(R.string.viewer_delete) { open(Tool.Delete) }
                                    }
                                }
                            } else if (info != null) {
                                val action = when (tool) {
                                    Tool.Caption -> {
                                        OutlinedTextField(draft, { draft = it.take(200) }, Modifier.fillMaxWidth(),
                                            label = { Text(stringResource(R.string.viewer_caption)) }, enabled = !busy)
                                        PhotoAction.Describe(draft)
                                    }
                                    Tool.Delete -> PhotoAction.Delete
                                    Tool.Cover -> PhotoAction.Cover
                                    else -> PhotoAction.Move(toReferences)
                                }
                                val label = when (action) {
                                    PhotoAction.Delete -> R.string.viewer_delete
                                    PhotoAction.Cover -> R.string.viewer_choose
                                    is PhotoAction.Move -> if (action.toReferences) R.string.viewer_reference else R.string.viewer_history
                                    else -> confirm
                                }
                                if (action == PhotoAction.Delete) Text(stringResource(R.string.viewer_confirm))
                                FlowRow {
                                    Button({ save(action) }, enabled = !busy && info.canChange && info.reference == !own &&
                                        (tool != Tool.Cover || editor) && (tool !in listOf(Tool.Move, Tool.Delete) || info.canRemove)) {
                                        Text(stringResource(if (conflict != null) confirm else label))
                                    }
                                    ViewerButton(R.string.viewer_cancel, !busy, ::back)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The photo went while its description was being written. The words can be copied before they go too. */
@Composable
private fun LostCaption(draft: String, close: () -> Unit) {
    AlertDialog(close, confirmButton = { ViewerButton(R.string.plant_page_photo_close, click = close) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.viewer_describe_gone))
            SelectionContainer { Text(draft) }
        }
    })
}

@Composable
internal fun ViewerButton(label: Int, enabled: Boolean = true, click: () -> Unit) {
    TextButton(onClick = click, enabled = enabled) { Text(stringResource(label)) }
}

@Composable
internal fun StepButton(next: Boolean, enabled: Boolean, click: () -> Unit) {
    IconButton(onClick = click, enabled = enabled) {
        Icon(painterResource(if (next) R.drawable.ic_chevron_right else R.drawable.ic_chevron_left),
            stringResource(if (next) R.string.plant_page_photo_next else R.string.plant_page_photo_previous))
    }
}

/** The viewer has a window of its own, whose clock and battery are white until it is told that the page is light. */
@Composable
private fun ReadableSystemBars(page: Color) {
    val view = LocalView.current
    val light = page.luminance() > .5f
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).run {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }
}
