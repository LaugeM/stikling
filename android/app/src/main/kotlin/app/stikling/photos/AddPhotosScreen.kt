package app.stikling.photos

import app.stikling.displayFormats
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.ActiveRecords
import app.stikling.BricolageFamily
import app.stikling.CollectionView
import app.stikling.OutlineButton
import app.stikling.LeaveDialog
import app.stikling.PhotoBitmapCache
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.SyncStatus
import app.stikling.collectionName
import app.stikling.failureMessage
import app.stikling.rememberPhotoCache
import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.measurements.OwnKindChoice
import app.stikling.measures.MeasureFields
import app.stikling.measures.DraftMeasurements
import java.util.UUID
import app.stikling.measures.rememberMeasureBoxes
import kotlinx.serialization.json.Json
import app.stikling.core.media.MediaStore
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.photos.PhotoDestination
import app.stikling.core.photos.PhotoDestinations
import app.stikling.core.plants.PlantPicture
import app.stikling.edits.SheetCopy
import app.stikling.core.storage.MainSpaces
import java.io.File
import app.stikling.core.storage.RecordSpace
import app.stikling.plants.LocalPhoto
import app.stikling.rememberKeptListState
import app.stikling.today.SubjectNames
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toLocalDateTime

private const val DAY_MILLIS = 86_400_000L
private const val SearchKey = "search"
private val WideFrom = 840.dp
private val Tile = 88.dp
private val Gap = 8.dp

/** The way in, under More: how many photos wait, when there are any. */
@Composable
internal fun AddPhotosRow(app: StiklingApplication, active: ActiveRecords?, onOpen: () -> Unit) {
    val state by app.photos.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { app.photos.load() }
    val count = state.waiting?.size ?: 0
    if (active?.canLog != true && count == 0 && state.missing.isEmpty()) return
    ListItem(
        modifier = Modifier.clickable(role = Role.Button, onClick = onOpen),
        supportingContent = if (count == 0 && state.missing.isEmpty()) null else {
            {
                Column {
                    if (count > 0) Text(pluralStringResource(R.plurals.photos_waiting, count, count))
                    if (state.missing.isNotEmpty()) Text(missingPhotosText(state.missing, waitingHere = false), color = MaterialTheme.colorScheme.error)
                }
            }
        },
    ) { Text(stringResource(R.string.photos_title), style = MaterialTheme.typography.titleMedium) }
}

/** What can be sent to, as far as it has been read. */
internal sealed interface Destinations {
    data object Loading : Destinations
    data object Failed : Destinations
    data class Ready(val list: PhotoDestinations) : Destinations
}

/** Who the page is for. Waiting photos belong to the phone, so they show even when nobody can add them. */
internal data class PhotoAccess(
    val space: RecordSpace?, val canAdd: Boolean, val collection: String?, val unavailable: String? = null, val canMeasure: Boolean = false,
    val person: RecordSpace = MainSpaces.person,
)

@Composable
internal fun AddPhotosRoute(
    app: StiklingApplication, sync: SyncStatus, view: CollectionView, launchers: PhotoLaunchers,
    onChosen: (Boolean) -> Unit = {}, onToday: (() -> Unit)? = null, onClose: () -> Unit,
) {
    val active = sync.active
    val state by app.photos.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { app.photos.load() }
    val language = LocalConfiguration.current.locales[0].language
    var attempt by remember { mutableIntStateOf(0) }
    key(active?.space) {
        val destinations by produceState<Destinations>(Destinations.Loading, view, attempt) {
            val space = active?.space ?: return@produceState
            value = try {
                withContext(Dispatchers.Default) {
                    Destinations.Ready(PhotoDestinations.load(app.records.open(), space, TimeZone.currentSystemDefault(), language))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Destinations.Failed
            }
        }
        val access = PhotoAccess(
            active?.space, active?.canLog == true,
            sync.memberships.firstOrNull { it.id == active?.collectionId }?.let { collectionName(it) },
            unavailable = if (active == null && sync.failed) stringResource(sync.failureMessage) else null,
            canMeasure = active?.canEdit == true, person = active?.person ?: MainSpaces.person,
        )
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            InboxNewPages(app, view, subjectPage = { kind, id -> if (kind == SubjectType.Plant) "plant:$id" else "propagation:$id" }) { newPage, openSubject ->
                AddPhotosScreen(
                    state, destinations, access, app.media,
                    onTake = { launchers.takePhoto(null) },
                    onChoose = { launchers.chooseFromGallery(null) },
                    onDiscard = { app.photos.discard(it) },
                    onMissingSeen = app.photos::missingSeen,
                    onRetry = {
                        app.photos.load()
                        attempt++
                    },
                    onClose = {
                        app.photos.pageClosed()
                        onClose()
                    },
                    modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
                    onChosen = onChosen,
                    onToday = onToday,
                    onNew = if (active?.canEdit == true) newPage else null,
                    ownMeasures = if (access.canMeasure && active?.space == view.space) photoMeasureKinds(app, view) else emptyList(),
                    onOpenSubject = { target -> openSubject(target.type, target.id) },
                    onPlaceEntry = { ids, dest, note, day, draft, receipt ->
                        app.photos.placeEntry(ids, dest, note, day, draft, measureReceipt = receipt.takeIf { draft.hasInput },
                            inboxEntryId = receipt.takeUnless { draft.hasInput })
                    },
                    savedOn = { ids, target, draft, receipt -> savedOnSubject(app, ids, target, draft, receipt) },
                )
            }
        }
    }
}

/** What has been typed and picked. It outlives turning the phone and the camera being open. */
@Stable
internal class PhotoChoices(
    unticked: Set<String> = emptySet(), selected: String? = null, note: String = "", day: Long? = null,
    search: String = "", discardAsked: Set<String> = emptySet(), seen: String? = null,
    ofForms: Set<String> = emptySet(), measures: MeasureDraft = MeasureDraft(),
    submittedIds: List<String> = emptyList(), submittedTo: String? = null,
    submittedReceipt: String? = null, submittedMeasures: MeasureDraft? = null,
    submittedNote: String? = null, submittedDay: Long? = null, savedSelection: String? = null,
) {
    var unticked by mutableStateOf(unticked)
    /** Photos chosen for a plant that isn't saved yet, which are only used here when they are ticked one by one. */
    var ofForms by mutableStateOf(ofForms)
    var selected by mutableStateOf(selected)
    private var savedSelection by mutableStateOf(savedSelection)
    val changedSelection get() = selected != savedSelection || unticked.isNotEmpty() || ofForms.isNotEmpty()
    var measures by mutableStateOf(measures)
    var submittedIds by mutableStateOf(submittedIds)
    var submittedTo by mutableStateOf(submittedTo)
    var submittedReceipt by mutableStateOf(submittedReceipt)
    var submittedMeasures by mutableStateOf(submittedMeasures)

    private var submittedNote by mutableStateOf(submittedNote)
    private var submittedDay by mutableStateOf(submittedDay)

    fun submitPhotos(ids: List<String>, target: PhotoTarget, receipt: String?) {
        submittedNote = note
        submittedDay = day
        submittedIds = ids
        submittedTo = saveTarget(target)
        submittedMeasures = measures.copy(open = null)
        submittedReceipt = receipt
    }

    // If both private copies were unavailable during restore, do not acknowledge the
    // old receipt or submit a blank replacement. Keep the handle for the next snapshot.
    private var missingNotes by mutableStateOf<ArrayList<String?>?>(null)
    private var inboxCopyToken: String? = null
    fun takeInboxCopy(folder: File): SheetCopy? = inboxCopyToken?.let {
        inboxCopyToken = null
        SheetCopy(folder, it)
    }
    val noteUnavailable get() = missingNotes != null
    fun editNote(value: String) {
        if (noteUnavailable) {
            submittedIds = emptyList()
            submittedTo = null
            submittedReceipt = null
            submittedMeasures = null
            submittedNote = null
            submittedDay = null
            missingNotes = null
        }
        note = value
    }

    val sameEntry get() = !noteUnavailable && submittedNote == note && submittedDay == day && submittedMeasures == measures.copy(open = null)
    var note by mutableStateOf(note)
    var day by mutableStateOf(day)
    var search by mutableStateOf(search)
    // A replacement or newly received photo is not part of an older confirmation.
    var discardAsked by mutableStateOf(discardAsked)
    /** The last result that was acted on, so a result is only acted on once. */
    var seen by mutableStateOf(seen)

    val hasEntry get() = noteUnavailable || measures.hasInput || day != null || note.isNotEmpty()
    val any get() = noteUnavailable || measures.hasInput || note.isNotBlank() || day != null || selected != null || unticked.isNotEmpty() || ofForms.isNotEmpty()

    fun isTicked(photo: WaitingPhoto) = if (photo.draft == null) photo.id !in unticked else photo.id in ofForms

    fun pickTarget(key: String?) {
        if (selected != key) { submittedReceipt = null; submittedIds = emptyList() }
        selected = key
    }

    fun tick(photo: WaitingPhoto, on: Boolean) {
        if (isTicked(photo) != on) { submittedReceipt = null; submittedIds = emptyList() }
        if (photo.draft == null) unticked = if (on) unticked - photo.id else unticked + photo.id
        else ofForms = if (on) ofForms + photo.id else ofForms - photo.id
    }

    fun tickAsAtFirst() {
        unticked = emptySet()
        ofForms = emptySet()
    }

    fun saved() {
        savedSelection = selected
        tickAsAtFirst()
        measures = MeasureDraft()
        note = ""
        day = null
        discardAsked = emptySet()
        submittedIds = emptyList()
        submittedTo = null
        submittedReceipt = null
        submittedMeasures = null
        submittedNote = null
        submittedDay = null
    }

    private fun snapshot(live: Any?, sent: String?) = listOf(
        ArrayList(unticked), selected, live, day, search, ArrayList(discardAsked), seen, ArrayList(ofForms),
        Json.encodeToString(measures), ArrayList(submittedIds), submittedTo, submittedReceipt,
        submittedMeasures?.let { Json.encodeToString(it) }, sent, submittedDay, savedSelection,
    )

    companion object {
        @Suppress("UNCHECKED_CAST")
        private fun fromSnapshot(row: List<Any?>, live: String, sent: String?) =
            PhotoChoices((row[0] as List<String>).toSet(), row[1] as String?, live, row[3] as Long?,
                row[4] as String, (row[5] as? List<String>).orEmpty().toSet(), row[6] as String?, (row[7] as List<String>).toSet(),
                (row.getOrNull(8) as? String)?.let { Json.decodeFromString<MeasureDraft>(it) } ?: MeasureDraft(),
                (row.getOrNull(9) as? List<String>).orEmpty(), row.getOrNull(10) as? String, row.getOrNull(11) as? String,
                (row.getOrNull(12) as? String)?.let { Json.decodeFromString<MeasureDraft>(it) }, sent,
                row.getOrNull(14) as? Long, row.getOrNull(15) as? String)

        // Existing subject-photo sheets retain their own saved-state contract.
        val Saver = listSaver<PhotoChoices, Any?>(
            save = { it.snapshot(it.note, it.submittedNote) },
            restore = { fromSnapshot(it, it[2] as String, it.getOrNull(13) as? String) },
        )

        /** The text actually sent and the text currently being edited form one snapshot.
         * Above a small inline budget only a private-file handle crosses Binder. The account's
         * ordinary SheetCopy directory is excluded from backup and is removed on sign-out. */
        fun inboxSaver(folder: File, owner: String) = listSaver<PhotoChoices, Any?>(
            save = { choices ->
                val sent = choices.submittedNote
                val handle = choices.missingNotes ?: if (choices.note.length.toLong() + (sent?.length ?: 0) > 8_192) {
                    val copy = choices.inboxCopyToken?.let { SheetCopy(folder, it) } ?: SheetCopy(folder)
                    choices.inboxCopyToken = copy.token
                    val key = copy.saveText("draft", Json.encodeToString(listOf(choices.note, sent)), privateOnly = true)
                    arrayListOf(copy.token, key)
                } else null
                if (handle == null) choices.snapshot(choices.note, sent) + owner
                else choices.snapshot(handle, null) + owner
            },
            restore = { row ->
                val raw = row[2]
                if (row.size > 16 && row[16] != owner) null
                else if (raw is String) fromSnapshot(row, raw, row.getOrNull(13) as? String)
                else {
                    val ref = raw as? List<*>
                    val token = ref?.getOrNull(0) as? String
                    val key = ref?.getOrNull(1) as? String
                    val pair = if (token == null || key == null) null else runCatching {
                        SheetCopy(folder, token).readText("draft", key)?.let { Json.decodeFromString<List<String?>>(it) }
                    }.getOrNull()?.takeIf { it.size == 2 && it[0] != null }
                    fromSnapshot(row, pair?.get(0).orEmpty(), pair?.get(1)).also {
                        it.inboxCopyToken = token?.takeIf { id -> runCatching { UUID.fromString(id) }.isSuccess }
                        if (pair == null) it.missingNotes = arrayListOf(token, key)
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AddPhotosScreen(
    state: PhotosState,
    destinations: Destinations,
    access: PhotoAccess,
    media: MediaStore,
    onTake: () -> Unit,
    onChoose: () -> Unit,
    onPlace: (ids: List<String>, target: PhotoTarget, note: String?, day: LocalDate?) -> Unit = { _, _, _, _ -> },
    onDiscard: (List<String>) -> Unit,
    onMissingSeen: (List<MissingPhotos>) -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    now: Instant = Clock.System.now(),
    zone: TimeZone = TimeZone.currentSystemDefault(),
    /** Whether something is typed or picked for photos that aren't added yet. */
    onChosen: (Boolean) -> Unit = {},
    ownMeasures: List<OwnKindChoice> = emptyList(),
    onPlaceEntry: ((List<String>, PhotoTarget, String?, LocalDate?, MeasureDraft, String) -> Job?)? = null,
    savedOn: suspend (List<String>, PhotoTarget, MeasureDraft, String?) -> Boolean = { _, _, _, _ -> false },
    onNew: ((SubjectType, List<String>) -> Unit)? = null,
    /** Opens the page of the plant or propagation a round of adding photos went to. Null when the caller has none. */
    onOpenSubject: ((PhotoTarget) -> Unit)? = null,
    onToday: (() -> Unit)? = null,
) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val owner = remember(access.person, access.space) { Json.encodeToString(listOf(access.person.id, access.space?.id)) }
    val folder = remember(app, access.person) { SheetCopy.folder(app.noBackupFilesDir, access.person) }
    val saver = remember(folder, owner) { PhotoChoices.inboxSaver(folder, owner) }
    val choices = rememberSaveable(owner, saver = saver) { PhotoChoices() }
    // Dropping a completed or explicitly abandoned draft also drops its private long-note file.
    // The usual SheetCopy age cleanup covers tasks removed by Android without notifying this route.
    fun forgetCopy() { choices.takeInboxCopy(folder)?.let { copy -> app.appScope.launch(Dispatchers.IO) { copy.clear() } } }
    fun closeInbox() { forgetCopy(); onClose() }
    fun saved() { forgetCopy(); choices.saved() }
    val boxes = rememberMeasureBoxes(ownMeasures.forDraft(choices.measures), emptyList(), choices.measures) { choices.measures = it }
    val waiting = state.waiting.orEmpty()
    // The photos are not read yet when the app has just come back, and the choices are still for them
    // The files stay in the inbox on exit; the unsent note, readings, date and selection do not.
    fun hasUnsentChoices() = choices.hasEntry || state.waiting?.isEmpty() != true && choices.changedSelection
    val chosen = hasUnsentChoices()
    SideEffect { onChosen(chosen) }
    val busy = null in state.busy
    var askingLeave by rememberSaveable(access.space?.id) { mutableStateOf(false) }
    fun close() {
        // Text input and Back can arrive in the same frame. Never discard from the last rendered flag.
        if (!busy) { if (hasUnsentChoices()) askingLeave = true else closeInbox() }
    }
    BackHandler { close() }
    if (askingLeave) LeaveDialog(stay = { askingLeave = false }) {
        if (!busy) { askingLeave = false; closeInbox() }
    }
    val ticked = waiting.filter(choices::isTicked)
    val result = state.page
    // Both are read before the places kept are asked for, since the two are in the same list
    val ready = state.waiting != null && destinations is Destinations.Ready
    val collection = access.space?.id.orEmpty()
    val list = rememberKeptListState(collection, ready)
    // The wide layout's own list of places
    val places = rememberKeptListState(collection, ready)
    LaunchedEffect(result?.id, list) {
        if (result == null || result.id == choices.seen) return@LaunchedEffect
        // What happened is said at the top, and the button is at the bottom
        if (waiting.isNotEmpty()) list.scrollToItem(0)
        choices.seen = result.id
        // The inbox and its latest result are shared by all openings of the page, the draft is not.
        val receipt = result.measureReceipt ?: result.inboxEntryId
        if (receipt != null && receipt == choices.submittedReceipt && choices.sameEntry &&
            result.added == choices.submittedIds.size && result.added > 0 &&
            result.target?.let(::saveTarget) == choices.submittedTo) saved()
    }

    LaunchedEffect(choices.submittedTo, choices.submittedIds, choices.submittedReceipt, state.waiting, state.readFailed, busy) {
        val dest = choices.submittedTo?.let(::readTarget) ?: return@LaunchedEffect
        val ids = choices.submittedIds
        val draft = choices.submittedMeasures ?: return@LaunchedEffect
        val receipt = choices.submittedReceipt
        if (!busy && dest.space == access.space && ids.isNotEmpty() && state.waiting != null && !state.readFailed &&
            waiting.none { it.id in ids } && savedOn(ids, dest, draft, receipt) && choices.submittedIds == ids &&
            choices.submittedReceipt == receipt && choices.sameEntry) saved()
    }

    val names = LocalResources.current.let { remember(it) { SubjectNames(it) } }
    val all = (destinations as? Destinations.Ready)?.list
    val shown = remember(all, choices.search) { all?.search(choices.search).orEmpty() }
    // As on the web, a choice the search has hidden doesn't count
    val selected = all?.selected(choices.selected, shown)
    val addedTarget = result?.takeIf { it.added > 0 }?.target?.takeIf { it.space == access.space }
    val addedTo = addedTarget?.let { all?.find(it.type, it.id) }?.let(names::of)
    val openAdded = addedTarget?.let { target -> onOpenSubject?.let { open -> { open(target) } } }

    val add = {
        if (!choices.noteUnavailable && selected != null && access.space != null) {
            val ids = ticked.map { it.id }
            val dest = PhotoTarget(access.space, selected.type, selected.id)
            val note = choices.note.ifBlank { null }
            val day = choices.day?.let(LocalDate::fromEpochDays)
            if (onPlaceEntry != null && (!choices.measures.hasInput || access.canMeasure && boxes.check())) {
                val receipt = UUID.randomUUID().toString()
                if (onPlaceEntry(ids, dest, note, day, choices.measures, receipt) != null)
                    choices.submitPhotos(ids, dest, receipt)
            } else if (onPlaceEntry == null && !choices.measures.hasInput) onPlace(ids, dest, note, day)
        }
    }
    // Never consume a photo held by an existing, unsaved form. An explicit selection containing one
    // remains intact; neither it nor part of the selection is silently moved to a different draft.
    val newButtons: (@Composable () -> Unit)? = onNew?.let { start -> {
        InboxNewButtons(ticked.isNotEmpty() && ticked.all { it.draft == null } && !busy && !state.readFailed) { type ->
            start(type, ticked.map { it.id })
        }
    } }
    val addButton: @Composable (Modifier) -> Unit = {
        AddButton(ticked.size, busy, enabled = !choices.noteUnavailable && !busy && !state.readFailed && ticked.isNotEmpty() && selected != null &&
            (!choices.measures.hasInput || access.canMeasure && onPlaceEntry != null), add, it)
    }
    val lines: (@Composable () -> Unit)? = if (result == null && state.missing.isEmpty() && state.coming.isEmpty() && !state.readFailed) null else {
        {
            if (result != null) PhotoResultLines(result, addedTo, access.collection, waitingHere = true, open = openAdded)
            for ((target, count) in state.coming) {
                val name = if (target.space == access.space) all?.find(target.type, target.id)?.let(names::of) else null
                Text(
                    if (name == null) pluralStringResource(R.plurals.photos_coming_somewhere, count, count)
                    else pluralStringResource(R.plurals.photos_coming, count, count, name),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            MissingPhotosLine(state.missing, waitingHere = true, onMissingSeen)
            if (state.readFailed) ErrorLine(stringResource(R.string.photos_read_failed), onRetry)
        }
    }

    var searchFocused by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= WideFrom
        val columns = columns(minOf(maxWidth, 600.dp) - 32.dp)
        when {
            waiting.isEmpty() -> Column(
                Modifier.widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Header(::close)
                if (choices.noteUnavailable || choices.note.isNotEmpty() || choices.day != null) NoteAndDay(emptyList(), choices, busy, now, zone, inbox = true)
                if (choices.measures.hasInput) {
                    DraftMeasurements(choices.measures)
                    if (state.waiting != null && !state.readFailed && !busy)
                        Text(stringResource(R.string.photos_not_saved), color = MaterialTheme.colorScheme.error)
                }
                when {
                    state.waiting == null && !state.readFailed ->
                        Text(stringResource(R.string.photos_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    busy -> Working()
                    result != null && result.added > 0 && !choices.hasEntry -> AllSorted(lines, ::close, addedTo, openAdded, onToday)
                    else -> {
                        lines?.invoke()
                        Empty(access, onTake, onChoose)
                    }
                }
            }
            wide -> Column(Modifier.widthIn(max = 1152.dp).fillMaxSize().padding(horizontal = 24.dp)) {
                Header(::close, inline = true)
                Row(Modifier.weight(1f).padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                    BoxWithConstraints(Modifier.weight(1f)) {
                        val beside = columns(maxWidth)
                        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(Gap)) {
                            photos(waiting, ticked, choices, beside, busy, now, zone, access.canAdd, lines, onTake, onChoose, onDiscard)
                            if (access.canAdd) item { NoteAndDay(ticked, choices, busy, now, zone, inbox = true) }
                            if (access.canMeasure || choices.measures.hasInput) item { MeasureFields(boxes, access.space.takeIf { access.canMeasure }, !busy && access.canMeasure) }
                        }
                    }
                    LazyColumn(
                        Modifier.width(400.dp).fillMaxHeight(), places,
                        contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(Gap),
                    ) {
                        where(destinations, access, shown, selected, choices, media, names, onRetry, addButton, newButtons, onSearchFocus = null)
                    }
                }
            }
            else -> {
                val typing = searchFocused && WindowInsets.isImeVisible
                // Again when the keyboard is up, since a short list can't scroll that far before
                LaunchedEffect(searchFocused, typing, list) {
                    val search = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == SearchKey }
                    if (searchFocused && search != null) list.scrollToItem(search.index)
                }
                Column(Modifier.widthIn(max = 600.dp).fillMaxSize()) {
                    LazyColumn(
                        Modifier.weight(1f), list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(Gap),
                    ) {
                        item { Header(::close, Modifier.padding(bottom = 8.dp)) }
                        photos(waiting, ticked, choices, columns, busy, now, zone, access.canAdd, lines, onTake, onChoose, onDiscard)
                        if (access.canAdd) item { NoteAndDay(ticked, choices, busy, now, zone, inbox = true) }
                        if (access.canMeasure || choices.measures.hasInput) item { MeasureFields(boxes, access.space.takeIf { access.canMeasure }, !busy && access.canMeasure) }
                        where(destinations, access, shown, selected, choices, media, names, onRetry, addButton = null, newButtons = newButtons,
                            onSearchFocus = { searchFocused = it })
                    }
                    // The results need the room while someone searches
                    if (access.canAdd && !typing) Surface {
                        Column {
                            HorizontalDivider()
                            addButton(Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                        }
                    }
                }
            }
        }
    }
}

private fun columns(width: Dp) = maxOf(1, ((width + Gap) / (Tile + Gap)).toInt())

private fun SubjectNames.of(destination: PhotoDestination) = when (val subject = destination.subject) {
    is Plant -> plant(subject).text
    is Propagation -> propagation(subject).text
}

@Composable
private fun Header(onClose: () -> Unit, modifier: Modifier = Modifier, inline: Boolean = false) {
    val back = @Composable {
        TextButton(
            onClick = onClose, contentPadding = PaddingValues(end = 12.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = null, Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.back))
        }
    }
    val title = @Composable {
        Text(
            stringResource(R.string.photos_title), Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineLarge,
        )
    }
    if (inline) Row(modifier.padding(top = 8.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) { back(); title() }
    else Column(modifier) { back(); title() }
}

/** Label type from DESIGN.md: small capitals that mark a part of the page. */
@Composable
private fun PartLabel(text: String, modifier: Modifier = Modifier) = Text(
    text.uppercase(LocalConfiguration.current.locales[0]),
    modifier.semantics { heading(); contentDescription = text },
    style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.6.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.03.em),
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun Working() = Row(
    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
    Text(stringResource(R.string.photos_working), style = MaterialTheme.typography.bodyLarge)
}

@Composable
internal fun ErrorLine(text: String, onRetry: () -> Unit) = Column {
    Text(
        text, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
    )
    TextButton(onRetry, contentPadding = PaddingValues(end = 12.dp)) { Text(stringResource(R.string.photos_retry)) }
}

@Composable
private fun Modifier.dashed(color: Color, radius: Dp) = drawBehind {
    val line = 1.5.dp.toPx()
    drawRoundRect(
        color, cornerRadius = CornerRadius(radius.toPx()),
        style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
    )
}

@Composable
private fun DashedCard(content: @Composable () -> Unit) = Column(
    Modifier.fillMaxWidth().dashed(MaterialTheme.colorScheme.outlineVariant, 14.dp).padding(20.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
) { content() }

@Composable
private fun Empty(access: PhotoAccess, onTake: () -> Unit, onChoose: () -> Unit) = DashedCard {
    if (!access.canAdd) {
        NoAccess(access)
        return@DashedCard
    }
    Text(stringResource(R.string.photos_empty), style = MaterialTheme.typography.bodyLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(Gap)) {
        Button(onChoose, Modifier.heightIn(min = 48.dp), shape = PhotoControl, contentPadding = PaddingValues(horizontal = 16.dp)) { Text(stringResource(R.string.photos_choose)) }
        Outline(stringResource(R.string.photos_take), enabled = true, onTake)
    }
    Text(
        stringResource(R.string.photos_share_note), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun AllSorted(lines: (@Composable () -> Unit)?, onClose: () -> Unit, addedTo: String?, openAdded: (() -> Unit)?,
                      onToday: (() -> Unit)?) = DashedCard {
    Text(stringResource(R.string.photos_all_sorted), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    lines?.invoke()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(Gap)) {
        if (addedTo != null && openAdded != null) Button(openAdded, Modifier.heightIn(min = 48.dp), shape = PhotoControl) {
            Text(stringResource(R.string.photos_open_subject, addedTo))
        }
        if (onToday != null) Outline(stringResource(R.string.inbox_go_today), true, onToday)
        Button(onClose, Modifier.heightIn(min = 48.dp), shape = PhotoControl) { Text(stringResource(R.string.photos_done)) }
    }
}

@Composable
private fun NoAccess(access: PhotoAccess) = Text(
    when {
        access.space != null ->
            stringResource(R.string.photos_not_allowed, access.collection ?: stringResource(R.string.photos_this_collection))
        else -> access.unavailable ?: stringResource(R.string.photos_loading)
    },
    style = MaterialTheme.typography.bodyLarge,
)

@Composable
private fun Outline(text: String, enabled: Boolean, onClick: () -> Unit) =
    OutlineButton(onClick, enabled = enabled, shape = PhotoControl, contentPadding = PaddingValues(horizontal = 16.dp)) { Text(text) }

@Composable
private fun AddButton(count: Int, busy: Boolean, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) = Button(
    onClick, modifier.fillMaxWidth().heightIn(min = 52.dp), enabled, shape = PhotoControl,
) {
    Text(
        when {
            busy -> stringResource(R.string.photos_working)
            count == 0 -> stringResource(R.string.photos_title)
            else -> pluralStringResource(R.plurals.photos_add, count, count)
        },
    )
}

private fun LazyListScope.photos(
    waiting: List<WaitingPhoto>, ticked: List<WaitingPhoto>, choices: PhotoChoices, columns: Int, busy: Boolean,
    now: Instant, zone: TimeZone, canAdd: Boolean, lines: (@Composable () -> Unit)?,
    onTake: () -> Unit, onChoose: () -> Unit, onDiscard: (List<String>) -> Unit,
) {
    if (lines != null) item { Column(Modifier.padding(bottom = 12.dp)) { lines() } }
    val (forms, own) = waiting.partition { it.draft != null }
    val (potForms, rest) = forms.partition { it.draftType == SubjectType.Pot }
    val (wishForms, others) = rest.partition { it.draftType == SubjectType.Wish }
    val (shelfForms,plantForms) = others.partition { it.draftType == SubjectType.Place }
    val ids = ticked.mapTo(HashSet()) { it.id }
    val discardIds = app.stikling.core.photos.confirmedInboxDiscard(choices.discardAsked, ids)
    fun tiles(photos: List<IndexedValue<WaitingPhoto>>) = items(photos.chunked(columns), key = { row -> "tiles-" + row.first().value.id }) { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(Gap)) {
            for ((index, photo) in row) {
                PhotoTile(photo, index + 1, photo.id in ids, busy, now, zone, Modifier.weight(1f)) { tick ->
                    choices.tick(photo, tick)
                    choices.discardAsked = emptySet()
                }
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    fun formLabel(title: Int, note: Int, first: Boolean) = item {
        Column(Modifier.padding(top = if (first) 0.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PartLabel(stringResource(title))
            Text(stringResource(note), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    val numbered = (own + plantForms + wishForms + shelfForms + potForms).withIndex().toList()
    if (own.isNotEmpty()) item { PartLabel(pluralStringResource(R.plurals.photos_waiting, own.size, own.size)) }
    tiles(numbered.take(own.size))
    var at = own.size
    if (plantForms.isNotEmpty()) {
        formLabel(R.string.photos_for_form, R.string.photos_for_form_note, at == 0)
        tiles(numbered.subList(at, at + plantForms.size))
        at += plantForms.size
    }
    if (wishForms.isNotEmpty()) {
        formLabel(R.string.photos_for_form_wish, R.string.photos_for_form_wish_note, at == 0)
        tiles(numbered.subList(at, at + wishForms.size))
        at += wishForms.size
    }
    if (shelfForms.isNotEmpty()) {
        formLabel(R.string.shelf_photos_add_title, R.string.shelf_photos_add_place_hint, at == 0)
        tiles(numbered.subList(at,at+shelfForms.size))
    }
    if (potForms.isNotEmpty()) {
        formLabel(R.string.photos_for_form_pot, R.string.photos_for_form_wish_note, numbered.size == potForms.size)
        tiles(numbered.takeLast(potForms.size))
    }
    item {
        FlowRow(
            Modifier.padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(Gap), verticalArrangement = Arrangement.spacedBy(Gap),
        ) {
            if (canAdd) {
                Outline(stringResource(R.string.photos_choose_more), !busy, onChoose)
                Outline(stringResource(R.string.photos_take), !busy, onTake)
            }
            if (discardIds.isEmpty()) TextButton(
                { choices.discardAsked = ids.toSet() }, Modifier.heightIn(min = 48.dp), enabled = !busy && ticked.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 12.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.photos_discard)) }
        }
    }
    if (discardIds.isNotEmpty()) item {
        DiscardCard(ticked, busy, onCancel = { choices.discardAsked = emptySet() }) {
            // Never use the current inbox to expand the selection the user approved.
            if (choices.discardAsked != discardIds) return@DiscardCard
            choices.discardAsked = emptySet()
            onDiscard(discardIds.toList())
            choices.tickAsAtFirst()
        }
    }
}

@Composable
private fun DiscardCard(ticked: List<WaitingPhoto>, busy: Boolean, onCancel: () -> Unit, onDiscard: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val taken = ticked.any { it.taken }
    Column(
        Modifier.fillMaxWidth().clip(PhotoControl).background(colors.errorContainer).border(1.dp, colors.error, PhotoControl)
            .padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(Gap),
    ) {
        Text(
            pluralStringResource(
                if (taken) R.plurals.photos_discard_confirm_taken else R.plurals.photos_discard_confirm, ticked.size, ticked.size,
            ),
            color = colors.onSurface, style = MaterialTheme.typography.bodyLarge,
        )
        if (taken) Text(
            stringResource(R.string.photos_discard_taken), color = colors.onSurface, style = MaterialTheme.typography.bodyLarge,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onDiscard, Modifier.heightIn(min = 48.dp), enabled = !busy, shape = PhotoControl,
                colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError),
            ) { Text(stringResource(R.string.photos_discard)) }
            TextButton(
                onCancel, Modifier.heightIn(min = 48.dp), enabled = !busy,
                colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface),
            ) { Text(stringResource(R.string.cancel)) }
        }
    }
}

@Composable
private fun PhotoTile(
    photo: WaitingPhoto, number: Int, ticked: Boolean, busy: Boolean, now: Instant, zone: TimeZone, modifier: Modifier,
    onTick: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    val cache = rememberPhotoCache()
    val label = stringResource(R.string.photos_tile, number, takenText(day(photo, now, zone), now, zone).replaceFirstChar { it.lowercase() })
    BoxWithConstraints(
        modifier.aspectRatio(1f).semantics { contentDescription = label }
            .toggleable(ticked, enabled = !busy, role = Role.Checkbox, onValueChange = onTick),
    ) {
        val targetPx = maxOf(
            if (constraints.hasBoundedWidth) constraints.maxWidth else 0,
            if (constraints.hasBoundedHeight) constraints.maxHeight else 0,
        )
        val maxPx = PhotoBitmapCache.bucketPx(targetPx, 384)
        val (fileKey, cached) = cache.peekFile(photo.thumbnail, maxPx)
        val image by produceState(cached, photo.id, maxPx, fileKey) {
            value = cached ?: cache.decodeFile(photo.thumbnail, maxPx)
        }
        Box(Modifier.matchParentSize().alpha(if (ticked) 1f else 0.5f).clip(shape).background(colors.primaryContainer)) {
            image?.let { Image(it, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        }
        if (ticked) {
            Box(Modifier.matchParentSize().border(3.dp, colors.primary, shape))
            Icon(
                painterResource(R.drawable.ic_check), contentDescription = null, tint = colors.onPrimary,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp)
                    .background(colors.primary, RoundedCornerShape(6.dp)).padding(3.dp),
            )
        } else Box(Modifier.matchParentSize().dashed(colors.outline, 8.dp))
    }
}

private fun day(photo: WaitingPhoto, now: Instant, zone: TimeZone) =
    photo.photo.taken(now, zone).first.instant.toLocalDateTime(zone).date

@Composable
private fun dateText(day: LocalDate): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(day, locale) { displayFormats.fullDate(locale, long = true).format(day.toJavaLocalDate()) }
}

@Composable
internal fun takenText(day: LocalDate, now: Instant, zone: TimeZone): String {
    val today = now.toLocalDateTime(zone).date
    return when (day) {
        today -> stringResource(R.string.photos_taken_today)
        today.minus(1, DateTimeUnit.DAY) -> stringResource(R.string.photos_taken_yesterday)
        else -> stringResource(R.string.photos_taken_on, dateText(day))
    }
}

/** The note and the day, as the web's composer has them: each photo keeps its own day until another is picked. */
@Composable
internal fun NoteAndDay(ticked: List<WaitingPhoto>, choices: PhotoChoices, busy: Boolean, now: Instant, zone: TimeZone, inbox: Boolean = false) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val picked = choices.day?.let(LocalDate::fromEpochDays)
    Column(Modifier.padding(top = 16.dp)) {
        if (choices.noteUnavailable) Text(stringResource(R.string.inbox_note_unavailable),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
        // A text field may save its own editing buffer as well. In the inbox the complete note
        // belongs only to PhotoChoices; a second copy must never enter the activity Bundle.
        CompositionLocalProvider(LocalSaveableStateRegistry provides (if (inbox) null else LocalSaveableStateRegistry.current)) {
            OutlinedTextField(
                choices.note, choices::editNote, Modifier.fillMaxWidth(), enabled = !busy, shape = PhotoControl,
                label = { Text(stringResource(R.string.photos_note)) },
                placeholder = { Text(stringResource(R.string.photos_note_hint)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                minLines = 1, maxLines = 6, colors = fieldColors(),
            )
        }
        val days = ticked.map { day(it, now, zone) }.toSortedSet()
        val text = when {
            picked != null -> stringResource(R.string.photos_happened_on, dateText(picked))
            days.isEmpty() -> null
            days.size == 1 -> takenText(days.first(), now, zone)
            choices.note.isBlank() -> stringResource(R.string.photos_taken_several)
            else -> stringResource(R.string.photos_taken_several_note, dateText(days.last()))
        }
        FlowRow(
            Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(
                { if (picked == null) picking = true else choices.day = null },
                Modifier.heightIn(min = 48.dp), enabled = !busy, contentPadding = PaddingValues(end = 8.dp),
            ) { Text(stringResource(if (picked == null) R.string.photos_earlier else R.string.photos_use_dates)) }
        }
    }
    if (picking) DayDialog(now.toLocalDateTime(zone).date, onCancel = { picking = false }) {
        choices.day = it
        picking = false
    }
}

// Fields are filled with the card colour, so they don't look switched off
@Composable
private fun fieldColors() = MaterialTheme.colorScheme.surface.let {
    OutlinedTextFieldDefaults.colors(focusedContainerColor = it, unfocusedContainerColor = it, disabledContainerColor = it)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DayDialog(today: LocalDate, onCancel: () -> Unit, onPick: (Long) -> Unit) {
    val last = today.toEpochDays() * DAY_MILLIS
    val picker = rememberDatePickerState(
        initialSelectedDateMillis = last,
        yearRange = 1970..today.year,
        selectableDates = remember(last) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= last
                override fun isSelectableYear(year: Int) = year <= today.year
            }
        },
    )
    val colors = DatePickerDefaults.colors(containerColor = MaterialTheme.colorScheme.surface)
    DatePickerDialog(
        colors = colors,
        onDismissRequest = onCancel,
        confirmButton = {
            TextButton({ picker.selectedDateMillis?.let { onPick(it / DAY_MILLIS) } }, enabled = picker.selectedDateMillis != null) {
                Text(stringResource(R.string.photos_pick_day))
            }
        },
        dismissButton = { TextButton(onCancel) { Text(stringResource(R.string.cancel)) } },
    ) { DatePicker(picker, Modifier.verticalScroll(rememberScrollState()), colors = colors) }
}

private fun LazyListScope.where(
    destinations: Destinations, access: PhotoAccess, shown: List<PhotoDestination>, selected: PhotoDestination?,
    choices: PhotoChoices, media: MediaStore, names: SubjectNames, onRetry: () -> Unit, addButton: (@Composable (Modifier) -> Unit)?,
    newButtons: (@Composable () -> Unit)?, onSearchFocus: ((Boolean) -> Unit)?,
) {
    val space = access.space
    if (space == null || !access.canAdd) {
        item { Box(Modifier.padding(top = 16.dp)) { NoAccess(access) } }
        return
    }
    item { PartLabel(stringResource(R.string.photos_where), Modifier.padding(top = if (addButton == null) 16.dp else 0.dp)) }
    when (destinations) {
        Destinations.Loading -> item { Text(stringResource(R.string.photos_loading), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Destinations.Failed -> item { ErrorLine(stringResource(R.string.photos_destinations_failed), onRetry) }
        is Destinations.Ready -> {
            item(key = SearchKey) {
                OutlinedTextField(
                    choices.search, { choices.search = it },
                    Modifier.fillMaxWidth().then(
                        if (onSearchFocus != null) Modifier.onFocusChanged { onSearchFocus(it.isFocused) } else Modifier,
                    ),
                    singleLine = true, shape = PhotoControl,
                    label = { Text(stringResource(R.string.photos_search)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), colors = fieldColors(),
                )
            }
            if (newButtons != null) item { newButtons() }
            if (addButton != null) item { addButton(Modifier.padding(vertical = Gap)) }
            if (shown.isEmpty()) item {
                DashedCard {
                    val none = choices.search.isBlank()
                    Text(stringResource(if (none) R.string.photos_no_destinations else R.string.photos_no_match))
                    if (!none) Outline(stringResource(R.string.photos_clear_search), enabled = true) { choices.search = "" }
                }
            }
            items(shown, key = { it.choiceKey }) { row ->
                val focus = LocalFocusManager.current
                DestinationRow(row, row == selected, space, media, names) {
                    // Closes the keyboard, so the button that adds the photos is there
                    focus.clearFocus()
                    choices.pickTarget(if (row == selected) null else row.choiceKey)
                }
            }
        }
    }
}

@Composable
private fun DestinationRow(
    row: PhotoDestination, selected: Boolean, space: RecordSpace, media: MediaStore, names: SubjectNames, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val name = names.of(row)
    Row(
        Modifier.fillMaxWidth().clip(PhotoControl)
            .background(if (selected) colors.primaryContainer else colors.surface)
            .border(if (selected) 2.dp else 1.dp, if (selected) colors.primary else colors.outlineVariant, PhotoControl)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 64.dp).padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        LocalPhoto(media, space, row.coverId?.let { PlantPicture(it, null, null) }, name,
            Modifier.size(48.dp).clearAndSetSemantics { })
        Column(Modifier.weight(1f)) {
            val italic = row.type == SubjectType.Plant && names.isBotanical(row.subject)
            Text(
                name,
                style = if (italic) MaterialTheme.typography.bodyLarge.copy(fontStyle = FontStyle.Italic, fontWeight = FontWeight.SemiBold)
                        else MaterialTheme.typography.titleMedium.copy(fontFamily = BricolageFamily),
            )
            Text(
                stringResource(if (row.type == SubjectType.Plant) R.string.photos_kind_plant else R.string.photos_kind_propagation),
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
            )
        }
        if (selected) Icon(painterResource(R.drawable.ic_check), contentDescription = null, Modifier.size(24.dp), tint = colors.primary)
    }
}
