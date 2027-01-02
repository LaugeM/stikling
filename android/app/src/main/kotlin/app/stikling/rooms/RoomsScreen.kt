package app.stikling.rooms

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.catalogue.dayText
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.model.PropagationType
import app.stikling.core.rooms.PlaceDetails
import app.stikling.core.rooms.PlaceRefusal
import app.stikling.core.rooms.PlaceRefused
import app.stikling.core.rooms.RoomIndex
import app.stikling.core.rooms.RoomPageView
import app.stikling.core.rooms.RoomReader
import app.stikling.core.rooms.lightCheckFields
import app.stikling.core.settings.DateStyle
import app.stikling.core.settings.SettingsReader
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.latestSettings
import app.stikling.edits.NewerVersion
import app.stikling.moving.Words
import app.stikling.maps.MapPageKind
import app.stikling.maps.MapPageRoute
import app.stikling.maps.MapParent
import app.stikling.maps.backTitle
import app.stikling.propagations.PropagationText
import app.stikling.settings.LocalUnits
import app.stikling.round.RoomRoundOrigin
import app.stikling.round.RoundRequest
import app.stikling.watering.LocalCardRound
import app.stikling.rememberKeptListState
import app.stikling.today.SubjectNames
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

private val PageWidth = 600.dp
private val RowGap = 10.dp

private sealed interface ListState {
    data object Loading : ListState
    data object Failed : ListState
    data class Ready(val index: RoomIndex) : ListState
}

private sealed interface PageState {
    data object Loading : PageState
    data object Failed : PageState
    data class Ready(val id: String, val view: RoomPageView?, val attempt: Int) : PageState
}

/** The sheets of this screen. */
private enum class Sheet { AddRoom, Menu, Rename, Merge, AddSpot, Remove, Light, Lost, Photo }

/** Immutable identity and the three raw values each answer was edited from. A later merge must not retarget an open sheet. */
private data class LightTarget(val id: String, val name: String, val fields: String) : java.io.Serializable

/** What is being saved, which says what to close when it has been and which words a refusal gets. */
private enum class Saving { AddRoom, AddSpot, Rename, Remove, Note, Switch, Light, Order, UsualOrder }

/** What an editor of this collection may change here. Null for everyone else. */
@Composable
internal fun roomsAccess(app: StiklingApplication, collection: CollectionView): RoomsAccess? {
    val sync by app.sync.state.collectAsState()
    val active = sync.active?.takeIf { it.space == collection.space && it.canEdit }
    return active?.let { owner ->
        RoomsAccess(owner, isCurrent = { app.sync.state.value.active == owner }, saved = { app.sync.localWrite(owner) })
    }
}

/** An old room screen must not launch its round in a newly opened collection. */
internal fun roomRoundStarter(space: RecordSpace, active: ActiveRecords?, start: ((RoundRequest) -> Unit)?,
    origin: RoomRoundOrigin = RoomRoundOrigin.RoomPage, current: () -> ActiveRecords?): ((String) -> Unit)? {
    if (active == null || active.space != space || !active.canLog || start == null) return null
    return { id ->
        if (current() == active) start(RoundRequest.Room(id, origin = origin))
    }
}

/** The rooms and spots of the collection, under More. Editors add, rename, set up and remove them. */
@Composable
internal fun RoomsScreen(
    collection: CollectionView,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** The room or spot to open on, and to go back from. */
    initialPlaceId: String? = null,
    /** What the button back from it says. */
    backLabel: Int = R.string.back,
    /** Opens a page by its kind and id, like "readings:id". Null hides the rows that open pages. */
    openPage: ((String) -> Unit)? = null,
    mapCaller: MapPageKind? = null,
) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val sync by app.sync.state.collectAsState()
    RoomsScreen(
        collection,
        person = sync.active?.takeIf { it.space == collection.space }?.person ?: MainSpaces.person,
        openStore = { app.records.open() },
        language = stringResource(R.string.today_language),
        onBack = onBack,
        modifier = modifier,
        initialPlaceId = initialPlaceId,
        backLabel = backLabel,
        access = roomsAccess(app, collection),
        startRound = roomRoundStarter(collection.space, sync.active, LocalCardRound.current) { app.sync.state.value.active },
        openPage = openPage,
        onHistory = openPage?.let { open -> { placeId -> open("spot-history:$placeId") } },
        mapCaller = mapCaller,
    )
}

/** [access] is null when the person may only look. */
@Composable
internal fun RoomsScreen(
    collection: CollectionView,
    openStore: suspend () -> RecordStore,
    language: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    initialPlaceId: String? = null,
    backLabel: Int = R.string.back,
    access: RoomsAccess? = null,
    onHistory: ((String) -> Unit)? = null,
    openPage: ((String) -> Unit)? = null,
    person: RecordSpace = MainSpaces.person,
    startRound: ((String) -> Unit)? = null,
    mapCaller: MapPageKind? = null,
) {
    val resources = LocalResources.current
    val names = remember(resources) { SubjectNames(resources) }
    val cuttings = remember(resources) { PropagationText(resources) }
    val space = collection.space
    val writer = viewModel<PlaceWriter>(key = "rooms:${space.owner}:${space.id}")

    // The open pages, the last one shown. Empty is the list of rooms.
    var redirected by rememberSaveable(space.id, initialPlaceId) { mutableStateOf(false) }
    // After an automatic root gains a sibling, the overview is its parent even until the list reread finishes.
    var overviewRestored by rememberSaveable(space.id, initialPlaceId) { mutableStateOf(false) }
    var stack by rememberSaveable(space.id, initialPlaceId) { mutableStateOf(listOfNotNull(initialPlaceId)) }
    var retry by remember { mutableIntStateOf(0) }
    val open = stack.lastOrNull()
    val popPage = {
        if ((initialPlaceId != null || redirected) && stack.size <= 1) onBack()
        else stack = stack.dropLast(1)
    }
    // Where each page was scrolled to. A page that is opened starts at its top, and Back returns to the place.
    val places = rememberSaveableStateHolder()
    fun forget(size: Int, id: String) = places.removeState(pageKey(size, id))
    val openPlace = { id: String ->
        forget(stack.size + 1, id)
        stack = stack + id
    }

    // What is half done on the page that is open. Another page starts without it.
    var sheet by rememberSaveable(open) { mutableStateOf<Sheet?>(null) }
    var draft by rememberSaveable(open) { mutableStateOf("") }
    // Null while it is the name that is saved, so it follows one that is changed on another device
    var renamed by rememberSaveable(open) { mutableStateOf<String?>(null) }
    var removeTarget by rememberSaveable(open) { mutableStateOf<String?>(null) }
    var sheetMessage by rememberSaveable(open) { mutableStateOf<String?>(null) }
    var twinId by rememberSaveable(open) { mutableStateOf<String?>(null) }
    var twinName by rememberSaveable(open) { mutableStateOf("") }
    var note by rememberSaveable(open) { mutableStateOf<String?>(null) }
    // The place as it was when its note or its name was opened to be changed
    var noteRow by rememberSaveable(open) { mutableStateOf<String?>(null) }
    var nameRow by rememberSaveable(open) { mutableStateOf<String?>(null) }
    // Its spots are deleted with a room, so the page can't tell afterwards
    var hadSpots by rememberSaveable(open) { mutableStateOf(false) }
    fun opened(row: String?) = row?.let { RawRecord.read(space, RecordKinds.places.name, it) }
    var pageMessage by rememberSaveable(open) { mutableStateOf<String?>(null) }
    var aboutOpen by rememberSaveable(open) { mutableStateOf(false) }
    var lightTarget by rememberSaveable(space.owner, space.id, open) { mutableStateOf<LightTarget?>(null) }
    var light by rememberSaveable(space.owner, space.id, open) { mutableStateOf(LightDraft()) }
    var ordering by rememberSaveable(open) { mutableStateOf(false) }
    var order by rememberSaveable(open) { mutableStateOf<List<String>?>(null) }
    var orderingRoomId by rememberSaveable(space.owner, space.id, open) { mutableStateOf<String?>(null) }
    var openedOrder by rememberSaveable(space.owner, space.id, open) { mutableStateOf<List<String>?>(null) }
    var orderSaid by rememberSaveable(open) { mutableStateOf<Int?>(null) }

    // The change this screen is waiting for. One asked for by a screen that was left is not answered here.
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by rememberSaveable { mutableStateOf<Saving?>(null) }

    var listState by remember(space) { mutableStateOf<ListState>(ListState.Loading) }
    var style by remember(person) { mutableStateOf(DateStyle.DayFirst) }
    val words = remember(resources) { Words(resources) }
    val date = { day: LocalDate -> dayText(day.toString(), language, style) }
    LaunchedEffect(collection, person, retry, language) {
        listState = try {
            val store = openStore()
            val zone = TimeZone.currentSystemDefault()
            style = SettingsReader(store.latestSettings(person, zone)?.data).choice("dates", DateStyle.entries)
                ?: DateStyle.DayFirst
            withContext(Dispatchers.Default) { ListState.Ready(RoomReader(store, space, zone).index(language)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ListState.Failed
        }
    }

    // Do not redirect while the person is typing a new room, even if a pull leaves just one.
    val sole = (listState as? ListState.Ready)?.index?.soleRoomId
    LaunchedEffect(sole, open, sheet) {
        if (openPage != null && initialPlaceId == null && !redirected && !overviewRestored && open == null && sheet == null && sole != null) {
            redirected = true
            openPlace(sole)
        }
    }

    var pageState by remember(space) { mutableStateOf<PageState>(PageState.Loading) }
    // Read the climate only after About is opened. Folding it again keeps the snapshot for this place.
    val withReadings = aboutOpen || (pageState as? PageState.Ready)?.takeIf { it.id == open }?.view?.conditions != null
    val attempt = retry
    LaunchedEffect(collection, open, attempt, language, withReadings) {
        if (open == null) return@LaunchedEffect
        // A place that was removed somewhere else stays on the screen while something typed about it is open here. After a
        // turn of the phone, or when Android ended the app, the page is made from the place as it was when that was opened.
        val shown = (pageState as? PageState.Ready)?.takeIf { it.id == open && it.view != null }
        val typedOn = opened(if (note != null) noteRow else if (renamed != null) nameRow else null)
        val read = try {
            withContext(Dispatchers.Default) {
                val reader = RoomReader(openStore(), space, TimeZone.currentSystemDefault())
                PageState.Ready(open, reader.page(open, language, typedOn.takeIf { shown == null }, withReadings), attempt)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PageState.Failed
        }
        val typing = note != null || renamed != null
        if (!typing || shown == null || (read as? PageState.Ready)?.view != null) pageState = read
    }
    val view = (pageState as? PageState.Ready)?.takeIf { it.id == open }?.view

    fun submit(kind: Saving, change: suspend PlaceSession.() -> PlaceOutcome) {
        val editing = access ?: return
        val request = Uuid.random().toString()
        if (!writer.run(request) { PlaceSession(openStore(), editing).change() }) return
        pending = request
        saving = kind
        sheetMessage = null
        pageMessage = null
        orderSaid = null
    }

    val done = writer.done
    LaunchedEffect(done) {
        if (done == null) return@LaunchedEffect
        val kind = saving
        if (done.request != pending || kind == null) {
            writer.taken()
            return@LaunchedEffect
        }
        pending = null
        writer.taken()

        // A refusal or a failure says so where the person is looking, and keeps what they typed
        fun say(text: String) {
            val wrapped = when (kind) {
                Saving.Rename -> resources.getString(R.string.rooms_rename_error, text)
                Saving.Remove -> resources.getString(R.string.rooms_remove_error, text)
                Saving.AddRoom, Saving.AddSpot -> text
                else -> resources.getString(R.string.rooms_save_error, text)
            }
            if (sheet != null) sheetMessage = wrapped else pageMessage = wrapped
        }

        when (val outcome = done.outcome) {
            PlaceOutcome.Saved -> {
                retry++
                when (kind) {
                    Saving.AddSpot -> sheet = null
                    Saving.Light -> {
                        sheet = null
                        lightTarget = null
                        writer.lightQuestion.clear()
                    }
                    Saving.Rename -> {
                        sheet = null
                        renamed = null
                        writer.nameQuestion.clear()
                    }
                    Saving.Note -> {
                        note = null
                        writer.noteQuestion.clear()
                    }
                    Saving.Remove -> {
                        sheet = null
                        // Back to the room of a removed spot, else to the list
                        val room = view?.room?.id
                        val above = stack.dropLast(1)
                        stack = when {
                            room == null -> emptyList()
                            above.lastOrNull() == room -> above
                            else -> {
                                forget(above.size + 1, room)
                                above + room
                            }
                        }
                    }
                    Saving.Order -> {
                        writer.orderQuestion.clear()
                        openedOrder = order
                        order = null
                        orderSaid = R.string.rooms_order_saved
                    }
                    Saving.UsualOrder -> {
                        writer.orderQuestion.clear()
                        openedOrder = null
                        order = null
                        orderSaid = R.string.rooms_order_usual_done
                    }
                    Saving.AddRoom, Saving.Switch -> Unit
                }
            }
            is PlaceOutcome.Added -> {
                retry++
                sheet = null
                if (kind == Saving.Rename) {
                    renamed = null
                    writer.nameQuestion.clear()
                }
                // A sole room replaced the overview. Adding a second one restores the overview as parent.
                val under = when {
                    kind == Saving.AddRoom && redirected && initialPlaceId == null -> {
                        redirected = false
                        overviewRestored = true
                        emptyList()
                    }
                    kind == Saving.Rename -> stack.dropLast(1)
                    else -> stack
                }
                forget(under.size + 1, outcome.id)
                stack = under + outcome.id
            }
            is PlaceOutcome.Existed -> sheetMessage = resources.getString(R.string.rooms_already_there, outcome.name)
            is PlaceOutcome.Twin -> {
                twinId = outcome.twin.id
                twinName = outcome.twin.name
                sheet = Sheet.Merge
            }
            is PlaceOutcome.Asks -> {
                retry++
                if (kind == Saving.Order || kind == Saving.UsualOrder) {
                    writer.orderQuestion.ask(outcome.question)
                } else if (kind == Saving.Rename) {
                    sheet = Sheet.Rename
                    writer.nameQuestion.ask(outcome.question)
                } else if (kind == Saving.Light) {
                    writer.lightQuestion.ask(outcome.question)
                } else {
                    writer.noteQuestion.ask(outcome.question)
                }
            }
            is PlaceOutcome.Refused -> {
                retry++
                when (kind) {
                    Saving.Order, Saving.UsualOrder -> writer.orderQuestion
                    Saving.Rename -> writer.nameQuestion
                    Saving.Light -> writer.lightQuestion
                    else -> writer.noteQuestion
                }.hide()
                say(refusalText(resources, outcome.why))
            }
            PlaceOutcome.Failed -> say(resources.getString(R.string.rooms_try_later))
        }
    }

    fun leaveNote() {
        note = null
        writer.noteQuestion.clear()
        // The page can have been kept as it was while the note was open
        retry++
    }

    BackHandler {
        when {
            ordering -> ordering = false
            note != null -> leaveNote()
            stack.isNotEmpty() -> popPage()
            else -> onBack()
        }
    }

    val busy = writer.busy
    fun show(next: Sheet?) {
        sheet = next
        sheetMessage = null
    }
    fun leaveName(next: Sheet?) {
        renamed = null
        writer.nameQuestion.clear()
        retry++
        show(next)
    }

    val rows = if (ordering && view != null) orderRows(view, order, names) else emptyList()
    // The usual-order button shares its row with Cancel. Do not announce the new order with the old
    // controls: the button appearing or disappearing would move Cancel just as someone goes to tap it.
    val read = pageState as? PageState.Ready
    val orderMessage = orderSaid?.takeIf { read?.id == open && read?.attempt == attempt }
        ?.let { stringResource(it) to false } ?: pageMessage?.let { it to true }

    Box(modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        val key = when {
            open == null -> LIST_KEY
            ordering -> orderKey(open)
            else -> pageKey(stack.size, open)
        }
        places.SaveableStateProvider(key) {
            var expanded by rememberSaveable(space.id) { mutableStateOf(emptyList<String>()) }
            val ready = if (open == null) listState is ListState.Ready else view != null
            val place = rememberKeptListState(space.id, ready)
            val mapBack = if (stack.size <= 1) mapCaller?.backTitle(view?.room?.name ?: view?.place?.name) else null
            LazyColumn(
                Modifier.widthIn(max = PageWidth).fillMaxWidth(),
                state = place,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp),
            ) {
                when {
                    open == null -> list(
                        listState, words, date,
                        mapBack = mapBack,
                        openPage = openPage,
                        onBack = onBack,
                        backLabel = backLabel,
                        moveHome = if (access != null && openPage != null) ({ openPage("move:") }) else null,
                        place = if (access != null && openPage != null) ({ openPage("place-after-move:") }) else null,
                        onOpen = openPlace,
                        drawing = { RoomsOverviewMap(space, collection.revision, language, openStore, openPlace) },
                        onRetry = { retry++ },
                        onAdd = access?.let {
                            {
                                draft = ""
                                show(Sheet.AddRoom)
                            }
                        },
                    )
                    ordering && (pageState as? PageState.Ready)?.id == open &&
                        (view == null || view.place.id != orderingRoomId || view.place.roomId != null || view.place.leftOn != null) ->
                        item(key = "order-unavailable") {
                            Hint(stringResource(R.string.rooms_walking_unavailable))
                            LinkButton(stringResource(R.string.rooms_title), {
                                ordering = false
                                stack = emptyList()
                            })
                        }
                    ordering && view != null -> orderPage(
                        view, rows,
                        changed = order != null,
                        message = orderMessage,
                        busy = busy,
                        question = writer.orderQuestion,
                        actions = OrderActions(
                            onMove = { from, to ->
                                if (from in rows.indices && to in rows.indices) {
                                    if (order == null) openedOrder = view.place.roundOrder
                                    writer.orderQuestion.clear()
                                    order = rows.map { it.id }.toMutableList().also { it.add(to, it.removeAt(from)) }
                                    orderSaid = null
                                    pageMessage = null
                                }
                            },
                            onSave = {
                                val ids = rows.map { it.id }
                                val answers = writer.orderQuestion.answers
                                submit(Saving.Order) { change { saveWalkingOrder(view.place.id, openedOrder, ids, answers) } }
                            },
                            onUsual = {
                                if (order == null && writer.orderQuestion.question == null) openedOrder = view.place.roundOrder
                                val answers = writer.orderQuestion.answers
                                submit(Saving.UsualOrder) { change { saveWalkingOrder(view.place.id, openedOrder, null, answers) } }
                            },
                            onCancel = { ordering = false },
                        ),
                    )
                    else -> page(
                        open, pageState, names, cuttings,
                        space = space, revision = collection.revision, date = date, canAddPhotos = access != null,
                        expanded = expanded, showAll = { expanded = expanded + it }, startRound = startRound,
                        leftMessage = (view?.place?.leftOn ?: view?.room?.leftOn)?.let {
                            words.get("Moving.FromBeforeTheMove", date(it))
                        },
                        onUseAgain = if (access != null && view != null) {
                            { submit(Saving.Switch) { useAgain(view.place.id) } }
                        } else null,
                        mapBack = mapBack,
                        onBack = popPage,
                        backLabel = when {
                            stack.size != 1 -> R.string.back
                            overviewRestored -> R.string.rooms_title
                            else -> backLabel
                        },
                        onOpen = openPlace,
                        onRetry = { retry++ },
                        onMore = { show(Sheet.Menu) }.takeIf { access != null || onHistory != null || openPage != null },
                        onAddSpot = access?.let {
                            {
                                draft = ""
                                show(Sheet.AddSpot)
                            }
                        },
                        aboutOpen = aboutOpen,
                        onAbout = { aboutOpen = !aboutOpen },
                        openPage = openPage,
                        note = NoteState(
                            note,
                            onDraft = {
                                if (note == null && it != null) {
                                    noteRow = view?.record?.json
                                    hadSpots = view?.spots?.isNotEmpty() == true
                                    writer.noteQuestion.clear()
                                }
                                if (it == null) leaveNote() else note = it
                                pageMessage = null
                            },
                            onSave = {
                                val text = note
                                val place = opened(noteRow)
                                val answers = writer.noteQuestion.answers
                                if (text != null && place != null) {
                                    // Nothing was typed, so there is nothing to save or to ask about
                                    val untouched = text.trim() == PlaceDetails.of(place.data).notes.orEmpty().trim()
                                    if (untouched && writer.noteQuestion.question == null) leaveNote()
                                    else submit(Saving.Note) { setNotes(place, text, answers) }
                                }
                            },
                            question = writer.noteQuestion,
                            hadSpots = hadSpots,
                        ),
                        actions = if (access == null || view == null) null else AboutActions(
                            onWindow = { direction, on ->
                                submit(Saving.Switch) { change { setWindow(view.place.id, direction, on) } }
                            },
                            onLightCheck = {
                                view.record?.let { record ->
                                    lightTarget = LightTarget(view.place.id, view.name, lightCheckFields(record.data).toString())
                                    light = LightDraft()
                                    writer.lightQuestion.clear()
                                    show(Sheet.Light)
                                }
                            },
                            onOutdoors = { on -> submit(Saving.Switch) { change { setOutdoors(view.place.id, on) } } },
                            onFrostFree = { on -> submit(Saving.Switch) { change { setFrostFree(view.place.id, on) } } },
                        ),
                        message = pageMessage,
                        busy = busy,
                    )
                }
            }
        }
    }

    // A room added from the list needs no page
    if (access != null && sheet == Sheet.AddRoom) {
        PlaceSheet(stringResource(R.string.rooms_add_room), onDismiss = { show(null) }, changed = draft.isNotBlank(), saving = busy) {
            NameForm(
                stringResource(R.string.rooms_new_room), draft,
                onDraft = {
                    draft = it
                    sheetMessage = null
                },
                message = sheetMessage,
                busy = busy,
                onSave = {
                    val name = draft
                    submit(Saving.AddRoom) { add(name, null) }
                },
                onCancel = { show(null) },
            )
        }
    }

    // Keep the sheet even if the page now shows a different place, or none at all.
    lightTarget?.takeIf { sheet == Sheet.Light }?.let { target ->
        val opened = remember(target) { Json.parseToJsonElement(target.fields).jsonObject }
        val original = remember(opened) { PlaceDetails.of(opened).light }
        val same = view?.takeIf { it.place.id == target.id }
        val saved = same?.details?.light ?: original
        val latest = same?.record?.data?.let(::lightCheckFields) ?: opened
        val enabled = access != null && same != null && !busy
        val missing = when {
            access == null -> R.string.plant_form_not_allowed
            (pageState as? PageState.Ready)?.id == open && same == null -> R.string.plant_form_err_place
            else -> null
        }
        CheckedLightSheet(
            formKey = "room-light|${space.owner}|${space.id}|${target.id}", placeName = target.name,
            answers = light.over(saved), onEdit = { light = light.edit(it, latest, question = writer.lightQuestion.question) },
            changed = light.changed, busy = busy, enabled = enabled, unavailable = missing,
            message = sheetMessage, inches = LocalUnits.current.inches, question = writer.lightQuestion,
            onSave = {
                if (enabled) {
                    val picks = writer.lightQuestion.answers
                    val draft = light
                    submit(Saving.Light) { change { draft.save(this, target.id, opened, picks) } }
                }
            },
            onDismiss = { lightTarget = null; writer.lightQuestion.clear(); show(null) },
        )
    }
    val here = view ?: return
    val id = here.place.id
    val readOnlyRows: @Composable () -> Unit = {
        if (onHistory != null) {
            ActionRow(stringResource(R.string.plant_story_spot_history_page_title),
                stringResource(R.string.plant_story_room_page_history_detail), { show(null); onHistory(id) })
        }
        if (openPage != null) {
            if (here.room == null) ActionRow(stringResource(R.string.rooms_menu_catalogue),
                stringResource(R.string.rooms_menu_catalogue_hint), { show(null); openPage("catalogue:$id") })
            ActionRow(stringResource(R.string.rooms_show_in_plants), stringResource(R.string.rooms_show_in_plants_detail),
                { show(null); openPage("plants-at:$id") })
        }
    }
    if (access == null) {
        if (sheet == Sheet.Menu && (onHistory != null || openPage != null)) {
            PlaceSheet(here.name, onDismiss = { show(null) }) { readOnlyRows() }
        }
        return
    }
    val spot = here.room != null
    val newName = renamed ?: here.place.name
    when (sheet) {
        null, Sheet.AddRoom -> Unit
        Sheet.Menu -> PlaceSheet(here.name, onDismiss = { show(null) }) {
            ActionRow(stringResource(R.string.rooms_rename), stringResource(R.string.rooms_rename_hint), {
                renamed = null
                nameRow = here.record?.json
                hadSpots = here.spots.isNotEmpty()
                writer.nameQuestion.clear()
                show(Sheet.Rename)
            })
            ActionRow(stringResource(R.string.rooms_menu_photo), stringResource(R.string.room_photos_hint), { show(Sheet.Photo) })
            if (!spot) ActionRow(stringResource(R.string.rooms_add_room), stringResource(R.string.rooms_menu_add_room_hint), {
                draft=""; show(Sheet.AddRoom)
            })
            if (!spot && openPage != null) {
                ActionRow(stringResource(R.string.r7_transfer_moving_rowtitle), stringResource(R.string.r7_transfer_moving_rowdetail), {
                    show(null)
                    openPage("move:room/$id")
                })
            }
            if (!spot) {
                ActionRow(stringResource(R.string.rooms_add_spot), stringResource(R.string.rooms_add_spot_hint), {
                    draft = ""
                    show(Sheet.AddSpot)
                })
            }
            val anything = here.plants.isNotEmpty() || here.propagations.isNotEmpty()
            if (!spot && anything && here.place.leftOn == null) {
                ActionRow(stringResource(R.string.rooms_order), stringResource(R.string.rooms_order_hint), {
                    show(null)
                    orderingRoomId = here.place.id
                    openedOrder = here.place.roundOrder
                    writer.orderQuestion.clear()
                    order = null
                    orderSaid = null
                    pageMessage = null
                    places.removeState(orderKey(id))
                    ordering = true
                })
            }
            readOnlyRows()
            if (here.plants.isNotEmpty() && here.place.leftOn == null && here.room?.leftOn == null) {
                ActionRow(stringResource(R.string.rooms_lost_track), stringResource(R.string.rooms_lost_track_hint), {
                    show(Sheet.Lost)
                })
            }
            if (!anything && here.spots.isEmpty()) {
                ActionRow(
                    stringResource(if (spot) R.string.rooms_remove_spot else R.string.rooms_remove_room),
                    stringResource(R.string.rooms_remove_hint),
                    { removeTarget = id; show(Sheet.Remove) },
                )
            }
        }
        Sheet.Photo -> PlaceSheet(stringResource(R.string.rooms_menu_photo), onDismiss = { show(null) }) {
            RoomPhotoAddButton(space,id,enabled=!busy)
            LinkButton(stringResource(R.string.rooms_cancel), { show(Sheet.Menu) })
        }
        Sheet.Lost -> RoomLostWatering(here, space, person, openStore,
            onCancel = { show(Sheet.Menu) }, onDismiss = { show(null) })
        Sheet.Rename -> PlaceSheet(here.name, onDismiss = { leaveName(null) }, changed = newName != here.place.name, saving = busy) {
            val save = {
                val name = renamed
                val place = opened(nameRow)
                val answers = writer.nameQuestion.answers
                // The page can be behind, so a name that wasn't changed here isn't saved over the one that is stored
                if (name == null || place == null) leaveName(null)
                else submit(Saving.Rename) { rename(place, name, mergeWith = null, answers) }
            }
            NameForm(
                stringResource(R.string.rooms_new_name, here.place.name), newName,
                onDraft = {
                    renamed = it.takeIf { name -> name != here.place.name }
                    sheetMessage = null
                },
                message = sheetMessage,
                busy = busy,
                onSave = save,
                onCancel = { leaveName(Sheet.Menu) },
            ) {
                val heading = stringResource(R.string.plant_form_name)
                NewerVersion(writer.nameQuestion, remember(heading) { PlaceWords(heading) }, enabled = !busy, onBringBack = save,
                    onLeave = { leaveName(null) }, modifier = Modifier.padding(top = 12.dp), goneNote = goneSpots(here, hadSpots))
            }
        }
        Sheet.Merge -> PlaceSheet(here.name, onDismiss = { leaveName(null) }, changed = newName != here.place.name, saving = busy) {
            Question(
                stringResource(R.string.rooms_merge_ask, twinName, here.name), null,
                stringResource(R.string.rooms_merge),
                message = sheetMessage,
                busy = busy,
                onAnswer = {
                    val name = newName
                    val twin = twinId
                    val answers = writer.nameQuestion.answers
                    opened(nameRow)?.let { place -> submit(Saving.Rename) { rename(place, name, mergeWith = twin, answers) } }
                },
                onCancel = { leaveName(Sheet.Menu) },
            )
        }
        Sheet.AddSpot -> PlaceSheet(here.name, onDismiss = { show(null) }, changed = draft.isNotBlank(), saving = busy) {
            NameForm(
                stringResource(R.string.rooms_new_spot_in, here.name), draft,
                onDraft = {
                    draft = it
                    sheetMessage = null
                },
                message = sheetMessage,
                busy = busy,
                onSave = {
                    val name = draft
                    submit(Saving.AddSpot) { add(name, id) }
                },
                onCancel = { show(null) },
            )
        }
        Sheet.Remove -> if (removeTarget != id) {
            // A live update or a restored old dialog cannot rename the target of a destructive action.
            LaunchedEffect(removeTarget, id) {
                show(null)
                pageMessage = resources.getString(R.string.garden_changed)
            }
        } else PlaceSheet(here.name, onDismiss = { show(null) }) {
            Question(
                stringResource(R.string.rooms_remove_ask, here.name),
                stringResource(R.string.rooms_remove_hint),
                stringResource(R.string.rooms_remove),
                message = sheetMessage,
                busy = busy,
                onAnswer = { submit(Saving.Remove) { remove(id) } },
                onCancel = { show(Sheet.Menu) },
            )
        }
        Sheet.Light -> Unit // Rendered above, independently of the current page view.
    }
}

private const val LIST_KEY = "list"

private fun orderKey(id: String) = "order|$id"

/** A page is told apart by how deep it is too, since the same place can be opened again further in. */
private fun pageKey(size: Int, id: String) = "page|$size|$id"

internal fun refusalText(resources: android.content.res.Resources, refused: PlaceRefused): String = when (refused.reason) {
    PlaceRefusal.NeedsName ->
        resources.getString(if (refused.isSpot) R.string.rooms_needs_name_spot else R.string.rooms_needs_name_room)
    PlaceRefusal.Slash -> resources.getString(R.string.rooms_name_slash)
    PlaceRefusal.NotEmpty -> resources.getString(R.string.rooms_not_empty, refused.name)
    PlaceRefusal.Gone -> resources.getString(R.string.rooms_gone_refusal)
    PlaceRefusal.Unreadable -> resources.getString(R.string.rooms_unreadable)
    PlaceRefusal.Role -> resources.getString(R.string.rooms_try_later)
}

@Composable
private fun BackButton(label: Int, onBack: () -> Unit, mapBack: String? = null) {
    app.stikling.problems.BackButton(mapBack ?: stringResource(label), onBack)
}

private fun LazyListScope.list(
    state: ListState,
    words: Words,
    date: (LocalDate) -> String,
    mapBack: String?,
    openPage: ((String) -> Unit)?,
    onBack: () -> Unit, backLabel: Int, moveHome: (() -> Unit)?, place: (() -> Unit)?,
    onOpen: (String) -> Unit,
    drawing: @Composable () -> Unit,
    onRetry: () -> Unit,
    onAdd: (() -> Unit)?,
) {
    item(key = "back") { BackButton(backLabel, onBack, mapBack) }
    item(key = "heading") {
        app.stikling.problems.Title(stringResource(R.string.rooms_title))
        app.stikling.problems.Muted(stringResource(R.string.map_home_row_detail))
    }
    when (state) {
        ListState.Loading -> item(key = "loading") { LoadingLine() }
        ListState.Failed -> item(key = "failed") { FailedLine(onRetry) }
        is ListState.Ready -> {
            if (state.index.stillToPlace > 0) item(key = "still-to-place") { WaitingRoomButton(state.index.stillToPlace, place) }
            // Rooms left behind are kept below, so a home with none of its own still starts here
            if (state.index.rooms.isEmpty()) {
                item(key = "empty") {
                    Text(stringResource(R.string.rooms_empty))
                    app.stikling.problems.Muted(
                        stringResource(R.string.rooms_overview_empty_hint),
                        Modifier.padding(top = 4.dp, bottom = 12.dp),
                    )
                }
            }
            if (onAdd != null) {
                item(key = "add") {
                    app.stikling.problems.PrimaryButton(
                        stringResource(R.string.rooms_add_room), true, onAdd,
                        Modifier.padding(top = if (state.index.rooms.isEmpty()) 0.dp else 8.dp, bottom = 12.dp),
                    )
                }
            }
            if (openPage != null && state.index.rooms.isNotEmpty()) {
                item(key = "home-map") {
                    OutlineButton(stringResource(R.string.map_home_title), {
                        openPage(MapPageRoute(MapPageKind.Home, MapParent(MapParent.Kind.Rooms)).page())
                    })
                }
                item(key = "overview-drawing") { drawing() }
                if (onAdd != null && state.index.rooms.size > 1) {
                    item(key = "arrange-home") {
                        OutlineButton(stringResource(R.string.map_home_edit_title), {
                            openPage(MapPageRoute(MapPageKind.HomeEdit, MapParent(MapParent.Kind.Rooms)).page())
                        })
                    }
                }
            }
            if (state.index.rooms.isNotEmpty() && moveHome != null) item(key = "moving-house") {
                ActionRow(stringResource(R.string.r7_transfer_moving_rowtitle), stringResource(R.string.r7_transfer_moving_rowdetail), moveHome)
            }
            for (room in state.index.rooms) {
                item(key = "room:${room.id}") {
                    PlaceRow(room.name, held(room.allPlants, room.allPropagations), onClick = { onOpen(room.id) })
                }
                for (spot in room.spots) {
                    item(key = "spot:${spot.id}") {
                        PlaceRow(spot.name, held(spot.plants, spot.propagations), onClick = { onOpen(spot.id) }, indented = true)
                    }
                }
            }
            if (state.index.oldRooms.isNotEmpty()) {
                item(key = "before-move") {
                    Text(
                        stringResource(R.string.r7_transfer_moving_beforethemove),
                        Modifier.padding(top = 16.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Hint(stringResource(R.string.r7_transfer_moving_beforethemovehint), Modifier.padding(vertical = 8.dp))
                }
                for (room in state.index.oldRooms) {
                    item(key = "old:${room.id}") {
                        val detail = room.leftOn?.let { words.get("Moving.LeftOn", date(it)) }
                            ?: held(room.allPlants, room.allPropagations)
                        PlaceRow(room.name, detail, onClick = { onOpen(room.id) })
                    }
                }
            }
        }
    }
}

private fun LazyListScope.page(
    open: String,
    state: PageState,
    names: SubjectNames,
    cuttings: PropagationText,
    space: RecordSpace,
    revision: Long,
    date: (LocalDate) -> String,
    canAddPhotos: Boolean,
    expanded: List<String>,
    showAll: (String) -> Unit,
    startRound: ((String) -> Unit)?,
    leftMessage: String?,
    onUseAgain: (() -> Unit)?,
    mapBack: String?,
    onBack: () -> Unit,
    backLabel: Int,
    onOpen: (String) -> Unit,
    onRetry: () -> Unit,
    onMore: (() -> Unit)?,
    onAddSpot: (() -> Unit)?,
    aboutOpen: Boolean,
    onAbout: () -> Unit,
    openPage: ((String) -> Unit)?,
    note: NoteState,
    actions: AboutActions?,
    message: String?,
    busy: Boolean,
) {
    item(key = "back") { BackButton(backLabel, onBack, mapBack) }
    when {
        state is PageState.Ready && state.id == open && state.view == null ->
            item(key = "gone") {
                Text(
                    stringResource(R.string.rooms_gone),
                    Modifier.padding(top = 16.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (openPage != null) LinkButton(stringResource(R.string.rooms_title), { openPage("room-list:") })
            }
        state is PageState.Ready && state.id == open ->
            pageReady(state.view!!, names, cuttings, space, revision, date, canAddPhotos, expanded, showAll, startRound, leftMessage,
                onUseAgain, onOpen, onMore, onAddSpot, aboutOpen, onAbout, openPage, note, actions, message, busy)
        state is PageState.Failed -> item(key = "failed") { FailedLine(onRetry) }
        else -> item(key = "loading") { LoadingLine() }
    }
}

private fun LazyListScope.pageReady(
    view: RoomPageView,
    names: SubjectNames,
    cuttings: PropagationText,
    space: RecordSpace,
    revision: Long,
    date: (LocalDate) -> String,
    canAddPhotos: Boolean,
    expanded: List<String>,
    showAll: (String) -> Unit,
    startRound: ((String) -> Unit)?,
    leftMessage: String?,
    onUseAgain: (() -> Unit)?,
    onOpen: (String) -> Unit,
    onMore: (() -> Unit)?,
    onAddSpot: (() -> Unit)?,
    aboutOpen: Boolean,
    onAbout: () -> Unit,
    openPage: ((String) -> Unit)?,
    note: NoteState,
    actions: AboutActions?,
    message: String?,
    busy: Boolean,
) {
    item(key = "heading") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                view.name,
                Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            if (onMore != null) {
                IconButton(onClick = onMore) {
                    Icon(painterResource(R.drawable.ic_more), stringResource(R.string.rooms_more_about, view.name), tint = MaterialTheme.colorScheme.onBackground)
                }
            }
        }
    }
    view.room?.let { parent ->
        item(key = "parent-room") { LinkButton(parent.name, { onOpen(parent.id) }) }
    }
    if (leftMessage == null) item(key = "count") { Hint(held(view.plants.size, view.propagations.size)) }
    if (leftMessage != null) {
        item(key = "left") {
            Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Hint(held(view.plants.size, view.propagations.size))
                Hint(leftMessage)
                if (onUseAgain != null) {
                    OutlineButton(stringResource(R.string.r7_transfer_moving_useagain), onUseAgain, enabled = !busy)
                }
            }
        }
    }
    if (startRound != null && view.hasRound) item(key = "round") {
        MainButton(stringResource(R.string.rooms_go_round), { startRound(view.place.id) }, enabled = !busy)
    }
    if (openPage != null) item(key = "room-map") {
        OutlineButton(stringResource(R.string.map_show_map), { openPage(MapPageRoute.forPlace(view.place.id)) })
    }
    // The shelf photos first, as on the web, then the plants under the spots they stand in
    item(key = "photos") {
        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionLabel(stringResource(R.string.room_photos_title))
            if (view.photos.isEmpty()) Hint(stringResource(R.string.room_photos_hint))
            RoomPhotoStrip(
                view.photos, space, date, revision,
                onOpenPhoto = openPage?.let { open -> { photoId -> open("shelfphoto:$photoId?from-room=${view.place.id}") } },
                onAllPhotos = openPage?.let { open -> { open("shelf:${view.place.id}") } },
            )
            if (canAddPhotos) RoomPhotoAddButton(space, view.place.id, enabled = !busy)
        }
    }
    for (group in view.groups) {
        val spot = group.spot
        val groupId = spot?.id ?: view.place.id
        if (spot != null) {
            item(key = "spot:${spot.id}") {
                PlaceRow(spot.name, held(spot.plants, spot.propagations), onClick = { onOpen(spot.id) })
            }
        } else if (view.spots.isNotEmpty()) {
            item(key = "in-room") { SectionLabel(stringResource(R.string.rooms_in_room)) }
        }
        val cards = group.shown(groupId in expanded)
        if (cards.isEmpty()) item(key = "empty:$groupId") { Hint(stringResource(R.string.rooms_spot_empty)) }
        for (subject in cards) {
            val page = when (subject) {
                is Plant -> "plant:${subject.id}"
                is Propagation -> "propagation:${subject.id}"
            }
            item(key = "$groupId:$page") {
                val name = when (subject) {
                    is Plant -> names.plant(subject)
                    is Propagation -> names.propagation(subject)
                }
                val stage = (subject as? Propagation)?.let { cuttings.stage(it.stage, it.type == PropagationType.Seed) }
                SubjectRow(name, names.botanicalUnderNickname(subject), stage, indented = spot != null,
                    onOpen = openPage?.let { open -> { open(page) } })
            }
        }
        if (cards.size < group.cards.size) item(key = "show-all:$groupId") {
            LinkButton(stringResource(R.string.rooms_show_all, group.cards.size), { showAll(groupId) })
        }
    }
    if (view.plants.isEmpty() && view.propagations.isEmpty() && view.spots.isEmpty()) {
        item(key = "nothing") {
            Column(Modifier.padding(top = 12.dp)) {
                Hint(stringResource(R.string.rooms_nothing))
                Hint(stringResource(R.string.rooms_empty_subjects_hint))
                if (view.room == null && onAddSpot != null) {
                    OutlineButton(stringResource(R.string.rooms_add_spot), onAddSpot, Modifier.padding(top = 8.dp))
                }
            }
        }
    }
    item(key = "about") { AboutRow(view, aboutOpen, onAbout) }
    if (aboutOpen) {
        item(key = "about-content") { AboutContent(view, note, actions, message, busy, openPage) }
    } else if (message != null) {
        item(key = "message") { Message(message, error = true) }
    }
}

/** The List Row: the name and one meta line, on Surface with a hairline. Opens something. */
@Composable
private fun PlaceRow(name: String, meta: String, onClick: () -> Unit, indented: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth()
            .padding(start = if (indented) 24.dp else 0.dp, bottom = RowGap)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { }
            .heightIn(min = 48.dp)
            .padding(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                name,
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
            )
            Text(meta, style = metaStyle())
        }
    }
}

/** A whole-row link to the plant or cutting, including for a viewer. */
@Composable
private fun SubjectRow(name: SubjectNames.Name, botanical: String?, stage: String?, indented: Boolean, onOpen: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth()
            .padding(start = if (indented) 24.dp else 0.dp, bottom = RowGap)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, shape)
            .then(if (onOpen == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onOpen))
            .heightIn(min = 48.dp)
            .padding(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name.text, style = if (name.italic) {
                // Bricolage has no italic, so a botanical name is set in the system font.
                MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic, fontSize = 16.sp,
                )
            } else MaterialTheme.typography.titleMedium, color = colors.onSurface)
            if (botanical != null) Text(botanical, style = metaStyle().copy(fontStyle = FontStyle.Italic))
            if (stage != null) Text(stage, style = metaStyle())
        }
    }
}

/** "3 plants, 1 propagation", as the web writes the line under a room or spot. */
@Composable
private fun held(plants: Int, propagations: Int): String {
    val plantText = pluralStringResource(R.plurals.rooms_plants, plants, plants)
    val propagationText = pluralStringResource(R.plurals.rooms_propagations, propagations, propagations)
    return when {
        plants == 0 && propagations == 0 -> stringResource(R.string.rooms_empty_place)
        propagations == 0 -> plantText
        plants == 0 -> propagationText
        else -> stringResource(R.string.rooms_plants_and_propagations, plantText, propagationText)
    }
}

@Composable
private fun metaStyle() = MaterialTheme.typography.bodySmall.copy(
    fontSize = 13.sp,
    lineHeight = 18.sp,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun LoadingLine() {
    CircularProgressIndicator(Modifier.padding(top = 16.dp))
}

@Composable
private fun FailedLine(onRetry: () -> Unit) {
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.rooms_failed),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.error,
        )
        OutlineButton(stringResource(R.string.rooms_try_again), onRetry)
    }
}
