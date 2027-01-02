package app.stikling.propagations
import app.stikling.sharing.PassOnPanel
import app.stikling.sharing.PassOnSheet
import app.stikling.sharing.ShareSheet
import app.stikling.sharing.passOnLinks
import app.stikling.sharing.passOnSynced
import app.stikling.core.plantform.LineageNotes
import app.stikling.mentions.*

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.contentDescription
import app.stikling.FormSheet
import app.stikling.numbers.yearOwnerIdentity
import app.stikling.swap.SwapPictures
import app.stikling.swap.SwapTile
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.isShiftPressed as keyShiftPressed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.isShiftPressed as pointerShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.crosses.LocalBreedingParentTitle
import app.stikling.crosses.PropagateBookLinks
import app.stikling.crosses.BatchCrossLinks
import app.stikling.CollectionView
import app.stikling.story.rememberGrowthRow
import app.stikling.shelves.markedShelfRoute
import app.stikling.R
import app.stikling.core.moving.FileSubject
import app.stikling.orders.rememberProfileFiles
import app.stikling.rooms.SectionLabel
import app.stikling.StiklingApplication
import app.stikling.core.model.PropagationType
import app.stikling.core.care.SubjectType
import app.stikling.core.propagations.*
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.maps.MapPageRoute
import app.stikling.dictionary.DictionaryLink
import app.stikling.dictionary.everydayLanguage
import app.stikling.labels.LabelSelectionBar
import app.stikling.labels.labelsPage
import app.stikling.photos.profilePhoto
import app.stikling.photos.PhotoTarget
import app.stikling.plantform.FormPlace
import app.stikling.plantform.LocalFormPlace
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plants.ControlShape
import app.stikling.plants.OpenPages
import app.stikling.plants.newBatchPage
import app.stikling.settings.LocalUnits
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

// A covered profile still owns its sheets. Reuse a slot only after leaving that level.
private val LocalPropagationDepth = androidx.compose.runtime.compositionLocalOf { 0 }

internal fun propagationActionsViewModelKey(space: RecordSpace, place: FormPlace = FormPlace.Propagate, depth: Int = 0) =
    "propagation-actions|${space.owner.name}|${space.id}|$place" + if (depth == 0) "" else "|$depth"

internal class PropagationVisit(val selection: MutableState<String?>, private val page: MutableState<String>) {
    val id get() = page.value

    fun startOver() {
        selection.value = null
        page.value = Uuid.random().toString()
    }
}

@Composable
internal fun rememberPropagationVisit(start: String? = null): PropagationVisit {
    val selection = rememberSaveable { mutableStateOf(start) }
    val page = rememberSaveable { mutableStateOf(Uuid.random().toString()) }
    return remember(selection, page) { PropagationVisit(selection, page) }
}

@Composable
internal fun PropagationRoute(
    view: CollectionView,
    /** The propagation to show without the list, from another page that [onBack] goes back to. */
    start: String? = null,
    /** A photo to open full screen once the profile is read, from All photos. Nothing happens if it isn't on it. */
    startPhoto: String? = null,
    onBack: () -> Unit = {}, backLabel: Int = R.string.back,
    /** Opens a plant that was potted up, or null to show it on top of this page. */
    openPlant: ((String) -> Unit)? = null,
    /** Opens the form for a propagation, or null to show it on top of this page. */
    edit: ((String) -> Unit)? = null,
    /** Opens the form for a new one, once. [onStarted] is told when that is done. */
    startNew: Boolean = false, onStarted: () -> Unit = {},
    /** Follow a diary link on the same navigation stack. */
    openMention: ((String) -> Unit)? = null,
    tabVisit: PropagationVisit? = null,
    /** An upstream collection link belongs to the list, never to a detail, sheet or editor. */
    listBack: (@Composable () -> Unit)? = null,
    /** Only the profile reached from a successful new-batch save carries this receipt. */
    dismissMade: (() -> Unit)? = null,
    /** Shown while there are none. It gets what starts one, or null for someone who can't. */
    empty: @Composable (add: (() -> Unit)?, openImport: (() -> Unit)?) -> Unit,
) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    // Discard the selection, search, loaded records and decoded images together on a switch.
    key(view.space.id, tabVisit?.id) {
        val profile = tabVisit ?: rememberPropagationVisit(start)
        var selected by profile.selection
        var search by rememberSaveable { mutableStateOf("") }
        var progress by rememberSaveable { mutableStateOf(Progress.Active) }
        // A chain of split origins, oldest first. A single ID saved by an earlier version still fits.
        var splitFrom by rememberSaveable { mutableStateOf<String?>(null) }
        // Picked for labels, dropped with the collection
        var selecting by rememberSaveable { mutableStateOf(false) }
        var picked by rememberSaveable { mutableStateOf(emptyList<String>()) }
        var pickAnchor by rememberSaveable { mutableStateOf<String?>(null) }
        val state = rememberLazyListState()
        // The diary can be covered by labels, an edit, a plant or a split without leaving this visit.
        val profiles = rememberSaveableStateHolder()
        fun forgetSplitOrigins() {
            splitFrom?.split('\n')?.forEach(profiles::removeState)
            splitFrom = null
        }
        val scope = rememberCoroutineScope()
        val visit = profile.id
        val guard = LocalUnsavedForms.current
        val formId = "propagation-sheet|$visit"
        val leave = {
            selected?.let(profiles::removeState)
            val from = splitFrom
            if (from != null) {
                splitFrom = from.substringBeforeLast('\n', "").ifEmpty { null }
                selected = from.substringAfterLast('\n')
            } else if (start == null) selected = null else onBack()
        }
        val back = {
            if (guard == null) leave() else guard.ask({ form, _ -> form.id == formId }, leave)
        }
        BackHandler(enabled = selected != null && !selecting, onBack = back)
        BackHandler(enabled = selecting) {
            selecting = false
            picked = emptyList()
            pickAnchor = null
        }
        var refresh by remember { mutableIntStateOf(0) }
        LifecycleEventEffect(Lifecycle.Event.ON_START) { refresh++ }
        val language = stringResource(R.string.today_language)
        val mentionSource = selected?.let { rememberMentionSource(app, view, it) }
        val resources = LocalResources.current
        val inches = LocalUnits.current.inches
        val text = remember(resources, language, inches) { PropagationText(resources, inches) }
        val depth = LocalPropagationDepth.current
        val actions: PropagationActionsViewModel = viewModel(
            key = propagationActionsViewModelKey(view.space, LocalFormPlace.current ?: FormPlace.Propagate, depth),
            factory = PropagationActionsViewModel.Factory,
        )
        SideEffect { actions.visit(visit, selected) }
        val notice = actions.notice?.takeIf { it.batchId == selected }
        val status by app.sync.state.collectAsStateWithLifecycle()
        // The two can arrive in different frames while the account changes
        val active = status.active?.takeIf { it.space == view.space }
        var pages by rememberSaveable { mutableStateOf(emptyList<String>()) }
        var batchBackName by rememberSaveable { mutableStateOf<String?>(null) }
        fun openBook(route: String, fromBatch: String? = null) {
            batchBackName = fromBatch
            pages = listOf("breeding:$route")
        }
        val add = { pages = listOf(newBatchPage()) }.takeIf { active?.canEdit == true }
        val swapAndBook: @Composable () -> Unit = {
            Column {
                if (selected == null) listBack?.invoke()
                val shortcuts: @Composable () -> Unit = {
                    TextButton(onClick = { pages = listOf("swap:") }) { Text(stringResource(R.string.offer_swaptitle)) }
                    TextButton(onClick = { pages = listOf("results:") }) { Text(stringResource(R.string.more_propagation_results)) }
                    TextButton(onClick = { pages = listOf("scan-label:") }) { Text(stringResource(R.string.scan_title)) }
                }
                // Side by side on one line on a wide screen, so a phone on its side still shows the first propagations.
                if (LocalConfiguration.current.screenWidthDp >= 600) Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { PropagateBookLinks(view) { openBook(it) } }
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) { shortcuts() }
                } else Column {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) { shortcuts() }
                    PropagateBookLinks(view) { openBook(it) }
                }
            }
        }
        val openImport = { pages = listOf("cutting-import:") }.takeIf { add != null && start == null }
        if (startNew && active != null) LaunchedEffect(Unit) {
            add?.invoke()
            onStarted()
        }
        val doing = rememberBatchDoing(app, selected ?: start, active, view.revision, deleted = back)
        if (pages.isNotEmpty()) {
            val fromBook = pages.first().startsWith("breeding:")
            CompositionLocalProvider(LocalPropagationDepth provides depth + 1,
                LocalBreedingParentTitle provides batchBackName.takeIf { fromBook }) {
                OpenPages(app, view, pages, if (fromBook || pages.first().startsWith("cutting-import:") || pages.first() in setOf("swap:", "results:", "scan-label:", "help:propagations/", "guide:taking-a-cutting")) R.string.propagate else R.string.back) { pages = it }
            }
        } else {
            // A split whose propagation wasn't shown before this page was left doesn't open it later. It is in the list.
            val activity = LocalActivity.current
            DisposableEffect(activity) {
                onDispose { if (activity?.isChangingConfigurations != true) actions.createdBatchOpened() }
            }
            if (active != null && actions.visit == visit && actions.sheet?.owner == active && actions.sheet?.batchId == selected) {
                CompositionLocalProvider(LocalMentionSource provides mentionSource) { PropagationSheets(actions, view, text, formId) }
            }
            // The offer to send whoever got a unit its history, right after giving it away
            var passOnShare by rememberSaveable(selected) { mutableStateOf(false) }
            if (passOnShare && active != null && selected != null) {
                ShareSheet(active, selected!!, true, onLink = true) { passOnShare = false }
            }
            if (active != null && active.canEdit && selected != null && actions.passOn == selected) {
                val batchId = selected!!
                val links = remember(active, batchId) { passOnLinks(app, active, batchId, true) }
                val carried by produceState<String?>(null, batchId, view.revision, language) {
                    value = try {
                        withContext(Dispatchers.Default) {
                            LineageNotes.read(app.records.open(), view.space, language).propagation(batchId)
                                .let { it.carried.takeIf { _ -> it.own == null } }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
                PassOnSheet(actions::dismissPassOn) {
                    PassOnPanel(signedIn = active.login != null, carriedNote = carried, links = links,
                        sync = { passOnSynced(app, active) },
                        addNote = { note -> actions.nameNote(active, batchId, note) },
                        close = actions::dismissPassOn,
                        onChangePage = { actions.dismissPassOn(); passOnShare = true })
                }
            }
            val profileFiles = rememberProfileFiles(app, active, FileSubject.Propagation, selected ?: start, view.revision)
            doing?.let { d -> BatchMenuSheets(d, profileFiles, openSwap = { pages = listOf("swap:") }) { id -> pages = listOf(labelsPage(cuttings = id)) } }
            val zone = remember { TimeZone.currentSystemDefault() }
            // What is on screen stays while it is read again, so a save doesn't lose the place
            Load(Triple(view.revision, refresh, language), {
                val store = app.records.open()
                val loader = PropagationLoader(store, view.space, zone)
                // The everyday names follow the language chosen in the settings, not the app's.
                val named = if (active != null) store.everydayLanguage(active, language, zone) else language
                Triple(loader, loader.load(Clock.System.now().toLocalDateTime(zone).date, language, app.names.everyday(named)), view)
            }) { (loader, list, loadedView) ->
                // A picked propagation that is gone is dropped, and an empty list leaves select mode
                LaunchedEffect(list) {
                    if (picked.isNotEmpty()) picked = picked.filter { list.batch(it) != null }
                    if (list.isEmpty) selecting = false
                }
                // A split opens the propagation it made, but only on the route that showed the one it came from.
                // The list must have the new id before it is shown, so "not found" never appears for it.
                LaunchedEffect(actions.createdBatch, list) {
                    val created = actions.createdBatch ?: return@LaunchedEffect
                    if (created.from != selected) {
                        actions.createdBatchOpened()
                    } else if (list.batch(created.id) != null) {
                        splitFrom = listOfNotNull(splitFrom, created.from).joinToString("\n")
                        selected = created.id
                        actions.createdBatchOpened()
                    }
                }
                // A direct link still owns a detail page (and a Back button) if its last batch
                // disappears. Only the Propagate tab should switch to the empty collection here.
                if (list.isEmpty && start == null) {
                    // A sheet still has to say that its batch was deleted.
                    LaunchedEffect(actions.hasOpenSheet) {
                        if (!actions.hasOpenSheet) {
                            selected?.let(profiles::removeState)
                            forgetSplitOrigins()
                            selected = null
                        }
                    }
                    // The last one was deleted on a page that is about to be left
                    if (doing?.isDeleting != true) {
                        if (start == null) BoxWithConstraints(Modifier.fillMaxSize()) {
                            val viewport = maxHeight
                            LazyColumn(Modifier.fillMaxSize()) {
                                item {
                                    Box(Modifier.padding(16.dp)) { swapAndBook() }
                                }
                                if (active == null) {
                                    item { Text(stringResource(R.string.prop_list_loading), Modifier.padding(16.dp)) }
                                } else if (active.canEdit) {
                                    // The existing first-run card can scroll inside the bounded viewport.
                                    item { Box(Modifier.heightIn(max = viewport)) { empty(add, openImport) } }
                                    item(key = "empty-help") {
                                        Column(Modifier.padding(horizontal = 16.dp)) {
                                            TextButton(onClick = { pages = listOf("help:propagations/") }) {
                                                Text(stringResource(R.string.prop_empty_help_link))
                                            }
                                            TextButton(onClick = { pages = listOf("guide:taking-a-cutting") }) {
                                                Text(stringResource(R.string.prop_empty_cutting_guide))
                                            }
                                        }
                                    }
                                } else {
                                    val owner = status.memberships.firstOrNull { it.id == active.collectionId && !it.gone }
                                        ?.ownerName?.trim()?.takeIf(String::isNotEmpty)
                                    item(key = "empty-view") { EmptySharedPropagations(owner) }
                                }
                            }
                        } else empty(add, openImport)
                    }
                    return@Load
                }
                val batch = list.batch(selected)
                val photos = remember { LocalPhotos(app.media, view.space, zone) { app.sync.fetchFullPhoto(view.space, it) } }
                BoxWithConstraints(Modifier.widthIn(max = 1200.dp).fillMaxSize().imePadding()) {
                    val split = maxWidth >= 840.dp && selected != null && start == null && !selecting
                    Row(Modifier.align(Alignment.TopCenter).widthIn(max = if (split) 1200.dp else 660.dp).fillMaxSize()) {
                        if (selected == null || split || selecting) {
                            Column(Modifier.weight(1f)) {
                                var shareName by rememberSaveable(view.space.id) { mutableStateOf<String?>(null) }
                                val name = shareName
                                if (name != null && active != null) {
                                    // Save the picker and its pending file with the route, even when the
                                    // sheet's own composition is recreated before the result is loaded.
                                    val pictureState = rememberSaveableStateHolder()
                                    FormSheet(close = { shareName = null }) {
                                        // Keep a pending document picker across a reload/restart; an old result
                                        // still belongs to the revision that produced it, never the incoming one.
                                        pictureState.SaveableStateProvider(name) {
                                            Load(list, { loadedView to list.experimentResult(name, language) }) { (source, result) ->
                                                if (result != null) ExperimentPicture(source, result, text, yearOwnerIdentity(active))
                                                else Text(stringResource(R.string.swap_pictures_draw_failed), Modifier.padding(16.dp))
                                            }
                                        }
                                    }
                                }
                                // Keep the previous rows while the next search is being grouped on Dispatchers.Default.
                                val request = Triple(list, progress, search)
                                Load(request, { request to BatchRows(list.filter(request.second, request.third), request.second, language) }) { (loadedRequest, shown) ->
                                    val current = loadedRequest == request
                                    val chosen = remember(picked) { picked.toHashSet() }
                                    BatchList(shown, list.size, list::slowerThanUsual, search, progress, selected, state, text, photos,
                                        Modifier.fillMaxWidth().weight(1f), add,
                                        onShare = { shareName = it },
                                        onImport = openImport,
                                        breeding = swapAndBook,
                                        selecting = selecting, picked = picked,
                                        onSelecting = {
                                            selecting = !selecting
                                            picked = emptyList()
                                            pickAnchor = null
                                        },
                                        onPicked = { id, shift ->
                                            if (current) {
                                                picked = pickCuttings(shown.pickedOrder, picked, pickAnchor, id, shift)
                                                pickAnchor = id
                                            }
                                        },
                                        onFilter = { query, filter ->
                                            search = query
                                            progress = filter
                                            scope.launch { state.scrollToItem(0) }
                                        },
                                        onOpen = { next ->
                                            if (next != selected) {
                                                selected?.let(profiles::removeState)
                                                forgetSplitOrigins()
                                                selected = next
                                            }
                                        })
                                    if (selecting) LabelSelectionBar(
                                        count = picked.size,
                                        canSelectAll = current && shown.rows.isNotEmpty(),
                                        canOpenLabels = current && chosen.isNotEmpty() && shown.rows.any { it.id in chosen },
                                        selectAllShown = { picked = (picked + shown.rows.map { it.id }).distinct() },
                                        clear = { picked = emptyList() },
                                        labels = {
                                            // The picked ones in the order of the list, as the web app sends them
                                            val ids = list.cuttingLabels(shown.pickedOrder, picked)
                                            if (current && ids.isNotEmpty()) pages = listOf(labelsPage(cuttings = ids.joinToString(",")))
                                        },
                                    )
                                }
                            }
                        }
                        if (selected != null && !selecting) {
                            if (split) VerticalDivider()
                            val batchId = checkNotNull(selected)
                            profiles.SaveableStateProvider(batchId) {
                                val addPhoto = profilePhoto(PhotoTarget(view.space, SubjectType.Propagation, batchId))
                                Column(Modifier.weight(1.2f)) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.weight(1f)) {
                                            TextButton(onClick = back, modifier = Modifier.heightIn(min = 48.dp)) {
                                                // After a split it goes back to the propagation it came from
                                                Text(stringResource(if (splitFrom == null) backLabel else R.string.back))
                                            }
                                        }
                                        if (batch != null && active != null) {
                                            var sharing by rememberSaveable { mutableStateOf(false) }
                                            TextButton({ sharing = true }) { Text(stringResource(R.string.publish_share)) }
                                            if (sharing) ShareSheet(active, batch.id, true) { sharing = false }
                                        }
                                        if (batch != null && active?.canEdit == true) IconButton({
                                            if (edit != null) edit(batch.id) else pages = listOf("editbatch:${batch.id}|${Uuid.random()}")
                                        }) {
                                            Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.batch_form_edit),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        if (batch != null && active != null && !active.canEdit) {
                                            IconButton({ pages = listOf(labelsPage(cuttings = batch.id)) }) {
                                                Icon(painterResource(R.drawable.ic_tag), stringResource(R.string.batch_end_propagations_det_print_label_menu))
                                            }
                                        } else if (batch != null) doing?.let { BatchMenuButton(it) }
                                    }
                                    if (batch == null) {
                                        BatchMissing(doing)
                                    } else {
                                        val role = if (active?.canEdit == true) CollectionRole.Editor
                                            else active?.role ?: CollectionRole.Viewer
                                        Load(listOf(loader, language, active?.personId, role),
                                            { loader.history(batch, language == "da", active?.personId, role) }) { history ->
                                            val diaryEntries = remember(history) { history.entries.map { it.id }.toSet() }
                                            val growth = rememberGrowthRow(view, batch.id, SubjectType.Propagation, diaryEntries)
                                            val outgoing = remember(history) { history.entries.flatMap { it.mentions } }
                                            WithNoteLinks(checkNotNull(mentionSource), outgoing, active?.canEdit == true,
                                                openMention ?: { pages = listOf(it) }) {
                                                val visibleHistory = if (active == null) history.copy(shelfPhotos = emptyList()) else history
                                                BatchProfile(batch, visibleHistory, text, photos, ProfileActions(
                                                    canLog = active?.canLog == true,
                                                    canEdit = active?.canEdit == true,
                                                    breeding = {
                                                        Column {
                                                            DictionaryLink(batch.propagation) { pages = listOf(it) }
                                                            BatchCrossLinks(view, batch.id) { openBook(it, batch.displayName) }
                                                        }
                                                    },
                                                    notice = notice, dismissMade = dismissMade.takeIf { batch.id == start },
                                                    open = { actions.open(it, batch.id, view.space) },
                                                    openPlant = openPlant ?: { pages = listOf("plant:$it") },
                                                    openPage = { pages = listOf(it) },
                                                    editWater = { pages = listOf("editbatch:${batch.id}|${Uuid.random()}|water") },
                                                    editMilestone = { field -> pages = listOf("editbatch:${batch.id}|${Uuid.random()}|${field.route}") },
                                                    dismissNotice = actions::dismissNotice,
                                                    openShelf = { photo -> if (active != null && app.sync.state.value.active == active) {
                                                        pages = listOf(markedShelfRoute(photo, SubjectType.Propagation, batch.id))
                                                    } },
                                                    onMap = { place -> pages = listOf(MapPageRoute.forSubject(place, batch.id, cutting = true)) },
                                                    addPhoto = { addPhoto(Modifier) },
                                                    doing = doing,
                                                    correct = { actions.open(SheetKind.Correct, batch.id, view.space, it.id, it) },
                                                    delete = { actions.open(SheetKind.Delete, batch.id, view.space, it.id, it) },
                                                    openPassOn = { actions.showPassOn(batch.id) }.takeIf { active?.canEdit == true },
                                                ), growth = growth, openPhoto = startPhoto, files = profileFiles,
                                                    rooting = { FirstRootIntervalLine(list, batch, text) })
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun <T : Any> Load(version: Any, read: suspend () -> T, content: @Composable (T) -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(version, attempt) {
        if (result?.isFailure == true) result = null
        result = preparePropagationView(read = read)
    }
    val data = result?.getOrNull()
    when {
        data != null -> content(data)
        result == null -> Text(stringResource(R.string.prop_list_loading), Modifier.padding(16.dp))
        else -> Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.prop_error))
            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.prop_retry)) }
        }
    }
}

@Composable
internal fun EmptySharedPropagations(owner: String?) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.propagate), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
        Text(if (owner == null) stringResource(R.string.prop_empty_shared)
            else stringResource(R.string.prop_empty_shared_owner, owner))
    }
}

@Composable
private fun ExperimentPicture(view: CollectionView, result: ExperimentResult, text: PropagationText, owner: String) {
    val kicker = stringResource(when {
        result.seeds && result.running -> R.string.prop_result_sprouted_so_far
        result.seeds -> R.string.prop_result_sprouted
        result.running -> R.string.prop_result_rooted_so_far
        else -> R.string.prop_result_rooted
    })
    val tiles = result.rows.map { row ->
        val detail = row.averageDays?.let { days ->
            pluralStringResource(R.plurals.prop_result_days, days, row.rooted, row.total, days)
        } ?: stringResource(R.string.prop_result_count, row.rooted, row.total)
        SwapTile(text.medium(row.medium), detail, true, row.photo?.id, row.photo?.frame, row.averageDays)
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(result.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        SwapPictures(view, tiles, owner, result.name, kicker)
    }
}

@Composable
private fun BatchList(
    shown: BatchRows, total: Int, slow: (Batch) -> Boolean, search: String, progress: Progress, selected: String?,
    state: LazyListState, text: PropagationText, photos: LocalPhotos, modifier: Modifier, add: (() -> Unit)?,
    onImport: (() -> Unit)?, breeding: @Composable () -> Unit, selecting: Boolean, picked: List<String>,
    onSelecting: () -> Unit, onPicked: (String, Boolean) -> Unit,
    onFilter: (String, Progress) -> Unit, onOpen: (String) -> Unit, onShare: (String) -> Unit,
) {
    val rows = shown.rows
    LazyColumn(modifier, state = state, contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            // The button drops under the title when large text leaves no room beside it
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text(stringResource(R.string.prop_list_title), Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineLarge)
                    Text(stringResource(R.string.cutting_list_shown_of, rows.size, total), style = MaterialTheme.typography.bodyMedium)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    if (!selecting && onImport != null) ImportLink(onImport)
                    // Everyone can pick rows for labels, as on the web
                    if (selecting || rows.isNotEmpty()) TextButton(onClick = onSelecting, Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(if (selecting) R.string.label_selection_done else R.string.label_selection_select))
                    }
                    if (add != null && !selecting) Button(add, Modifier.heightIn(min = 48.dp), shape = ControlShape,
                        contentPadding = PaddingValues(start = 12.dp, end = 16.dp)) {
                        Icon(painterResource(R.drawable.ic_plus), null, Modifier.size(20.dp))
                        Text(stringResource(R.string.batch_form_add), Modifier.padding(start = 6.dp))
                    }
                }
            }
        }
        item(key = "breeding") { breeding() }
        item {
            OutlinedTextField(search, { onFilter(it, progress) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.prop_list_search_label)) },
                placeholder = { Text(stringResource(R.string.cutting_list_search_hint)) }, singleLine = true)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (value in Progress.entries) {
                    FilterChip(progress == value, { onFilter(search, value) }, modifier = Modifier.heightIn(min = 48.dp),
                        label = { Text(stringResource(when (value) {
                            Progress.Active -> R.string.prop_list_progress_active
                            Progress.Finished -> R.string.prop_list_progress_finished
                            Progress.All -> R.string.prop_list_progress_all
                        })) })
                }
            }
            if (search.isNotBlank() || progress != Progress.Active) {
                TextButton(onClick = { onFilter("", Progress.Active) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.prop_list_clear_filters))
                }
            }
        }
        if (rows.isEmpty()) item {
            Text(stringResource(when {
                search.isNotBlank() -> R.string.prop_list_no_match
                progress == Progress.Active -> R.string.prop_list_nothing_in_progress
                else -> R.string.prop_list_none_finished
            }))
            if (search.isNotBlank()) TextButton(onClick = { onFilter("", progress) }) {
                Text(stringResource(R.string.prop_list_clear_search))
            }
        }
        items(if (selecting) shown.pickingItems else shown.items, key = { it.key }, contentType = { it::class }) { item ->
            when (item) {
                is BatchListItem.Heading -> ExperimentHeading(item.experiment, text, onShare)
                is BatchListItem.StageHeading -> SectionLabel(stringResource(R.string.prop_list_stage_count, text.stage(item.stage), item.count))
                is BatchListItem.Entry -> ExperimentOrBatchRow(item.batch, if (selecting) null else item.experiment,
                    slow(item.batch), picked, text, photos, selecting, selected, onPicked, onOpen)
            }
        }
    }
}

@Composable
private fun ExperimentHeading(group: BatchExperiment, text: PropagationText, onShare: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val count = group.batches.size
        Text("${group.name} (${pluralStringResource(R.plurals.prop_experiment_batches, count, count)})",
            style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        if (!group.oneMedium) {
            val label = stringResource(R.string.prop_result_share, group.name)
            TextButton(onClick = { onShare(group.name) }, modifier = Modifier.semantics { contentDescription = label }) {
                Text(stringResource(R.string.swap_pictures_share))
            }
        }
        if (group.differences.size > 1) Text(text.comparisonCaution(group.differences))
    }
}

@Composable
private fun ExperimentOrBatchRow(
    row: Batch, experiment: BatchExperiment?, slow: Boolean, picked: List<String>, text: PropagationText, photos: LocalPhotos,
    selecting: Boolean, selected: String?, onPicked: (String, Boolean) -> Unit, onOpen: (String) -> Unit,
) {
    val checked = row.id in picked
    val body: @Composable () -> Unit = {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (selecting) Checkbox(checked, null)
            val cover = row.cover
            if (cover != null) photos.Show(cover, row.displayName, Modifier.size(64.dp), thumbnail = true)
            else if (!row.propagation.isActive) {
                Icon(painterResource(R.drawable.ic_care_feed), null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column(Modifier.weight(1f)) {
                if (experiment != null) {
                    Text(text.experimentLabel(experiment, row), style = MaterialTheme.typography.titleMedium)
                }
                Identity(row, text, Modifier.fillMaxWidth(), compact = true, experiment = experiment != null)
                if (slow) Text(stringResource(R.string.prop_experiment_slow), style = MaterialTheme.typography.bodyMedium)
                if (experiment != null) {
                    // The span is decorative; TalkBack already reads the real count and outcome.
                    experiment.barShare(row)?.let { share ->
                        LinearProgressIndicator(progress = { share }, modifier = Modifier.fillMaxWidth().clearAndSetSemantics {})
                    }
                    text.experimentMilestones(row)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    val batch = row.propagation
                    if (batch.isActive) text.outcome(batch.pottedUpCount, batch.givenAwayCount, batch.failedCount)
                        .takeIf(String::isNotEmpty)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
    }
    if (selecting) {
        // Observe hardware Shift without consuming a touch, keyboard activation, scroll or TalkBack click.
        var shift by remember(row.id) { mutableStateOf(false) }
        val modifiers = Modifier.onPreviewKeyEvent { shift = it.keyShiftPressed; false }.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) shift = awaitPointerEvent(PointerEventPass.Initial).keyboardModifiers.pointerShiftPressed
            }
        }
        // While picking, a row is ticked instead of opened
        Surface(
            modifier = modifiers.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                value = checked, role = Role.Checkbox, onValueChange = { onPicked(row.id, shift); shift = false },
            ),
            shape = MaterialTheme.shapes.large,
            color = if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        ) { body() }
    } else Surface(onClick = { onOpen(row.id) }, shape = MaterialTheme.shapes.large,
        color = if (selected == row.id) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { body() }
}

@Composable
internal fun Identity(batch: Batch, text: PropagationText, modifier: Modifier, compact: Boolean, experiment: Boolean = false) {
    val p = batch.propagation
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val style = MaterialTheme.typography
        val accent = MaterialTheme.colorScheme.onPrimaryContainer
        val number = batch.number?.let { stringResource(R.string.prop_number, it) }
        val botanical = p.nickname.isNullOrBlank() && !p.genus.isNullOrBlank()
        Text(buildAnnotatedString {
            number?.let { append("$it ") }
            // Bricolage has no italic, so a botanical name is set in the system font
            if (botanical) withStyle(SpanStyle(fontFamily = FontFamily.Default, fontStyle = FontStyle.Italic)) { append(batch.displayName) }
            else append(batch.displayName)
        },
            if (compact) Modifier else Modifier.semantics { heading() },
            style = if (compact) style.titleLarge else style.headlineLarge,
            maxLines = if (compact && !app.stikling.largeText()) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
        if (!p.nickname.isNullOrBlank()) batch.botanical?.let {
            Text(it, style = style.bodyMedium, fontStyle = if (p.genus.isNullOrBlank()) null else FontStyle.Italic)
        }
        if (compact && batch.parent == null && (p.nickname.isNullOrBlank() || batch.botanical == null)) {
            batch.everyday?.let { Text(it, style = style.bodyMedium) }
        }
        // The list shows the cross ahead of the parent plant. The profile keeps the plant, since the cross has its own link.
        val origin = if (compact) batch.parent else batch.parentPlant
        origin?.let {
            Text(stringResource(if (batch.probably && (!compact || !batch.parentIsCross)) R.string.prop_probably else R.string.prop_card_from, it),
                style = style.bodyMedium)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            if (p.isActive || (experiment && batch.daysToRoot == null)) batch.days?.let { days ->
                val word = stringResource(if (days == 1) R.string.prop_thumb_day_one else R.string.prop_thumb_day_other)
                // Read out as one, or the word can be said without the number
                Row(Modifier.clearAndSetSemantics { this.text = AnnotatedString("$days $word") },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(days.toString(), style = if (compact) style.headlineMedium else style.headlineLarge, color = accent)
                    Text(word, style = style.bodyMedium, color = accent)
                }
            }
            Text(text.stage(batch.stage, p.type == PropagationType.Seed), style = style.labelLarge, color = accent)
        }
        Text(text.summary(batch), style = style.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun ImportLink(open: () -> Unit) {
    TextButton(onClick = open, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.r7_transfer_tidy_importpropstitle))
    }
}
