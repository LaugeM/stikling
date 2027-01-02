package app.stikling.plants
import app.stikling.core.tour.TourStop
import app.stikling.tour.tourMark
import app.stikling.sharing.PassOnPanel
import app.stikling.sharing.PassOnSetup
import app.stikling.sharing.PassOnSheet
import app.stikling.sharing.ShareSheet
import app.stikling.rooms.LinkButton
import app.stikling.sharing.passOnLinks
import app.stikling.sharing.passOnSynced
import app.stikling.mentions.*

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import app.stikling.CollectionView
import app.stikling.story.rememberGrowthRow
import app.stikling.shelves.markedShelfRoute
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.guides.CareGuide
import app.stikling.core.moving.FileSubject
import app.stikling.guides.CareGuideLink
import app.stikling.orders.LocalProfileFiles
import app.stikling.orders.rememberProfileFiles
import app.stikling.StiklingApplication
import app.stikling.comingback.DraftReminder
import app.stikling.comingback.staysNote
import app.stikling.core.timeline.BringBackChoice
import app.stikling.core.care.SubjectType
import app.stikling.core.today.NoteShown
import app.stikling.edits.NewerVersion
import app.stikling.edits.submissionKey
import app.stikling.edits.SheetCopy
import app.stikling.edits.sheetOwner
import app.stikling.today.OnTimePassing
import app.stikling.largeText
import app.stikling.core.care.CareKind
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordKey
import app.stikling.measures.DraftMeasurements
import app.stikling.measures.measureLine
import app.stikling.measures.rememberMeasureBoxes
import app.stikling.plantform.GuardForm
import app.stikling.plantform.LocalFormPlace
import app.stikling.plantform.LocalOpenForms
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.core.care.WateringForm
import app.stikling.core.model.Pest
import app.stikling.problems.LocalOpenProblem
import app.stikling.problems.closedProblemRows
import app.stikling.problems.LocalReportProblem
import app.stikling.problems.Pages
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.PromiseOf
import app.stikling.core.plantform.PlantAction
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.plants.*
import app.stikling.core.propagations.Batch
import app.stikling.growing.FloweringBadge
import app.stikling.growing.FloweringCard
import app.stikling.growing.Growing
import app.stikling.growing.GrowingSheets
import app.stikling.growing.LeafCard
import app.stikling.growing.StillFlowering
import app.stikling.growing.rememberGrowing
import app.stikling.promises.PromisesCard
import app.stikling.promises.PromisesSheets
import app.stikling.promises.rememberPromises
import app.stikling.core.today.WateringForms
import app.stikling.dictionary.DictionaryLink
import app.stikling.dictionary.NameLinks
import app.stikling.dictionary.NameNoteLines
import app.stikling.photos.profilePhoto
import app.stikling.photos.PhotoTarget
import app.stikling.propagations.PropagationText
import app.stikling.settings.LocalUnits
import app.stikling.today.SubjectNames
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** Where the page leads. */
internal class PlantLinks(
    val back: () -> Unit, val backLabel: Int, val plant: (String) -> Unit, val room: (String) -> Unit, val propagation: (String) -> Unit,
    /** Opens the form for this plant, or for a young plant from it. Null for someone who can't change plants. */
    val edit: (() -> Unit)? = null, val young: (() -> Unit)? = null,
    /** Starts a propagation from it. */
    val propagate: (() -> Unit)? = null,
    /** Makes a label for it. */
    val labels: (() -> Unit)? = null,
    /** Local cross-book path; editors get the three actions, everyone can read a related cross. */
    val breeding: ((String) -> Unit)? = null,
    val story: (() -> Unit)? = null,
    val family: (() -> Unit)? = null,
    val roomMap: ((String) -> Unit)? = null,
    /** The notes on its name and its page in the dictionary. */
    val names: NameLinks? = null,
    /** The calendar of when plants flower. */
    val flowering: (() -> Unit)? = null,
    val mentionPage: (String) -> Unit = {},
    val copyPlant: (() -> Unit)? = null,
) {
    /** The same with another way [back]. */
    fun goingBack(back: () -> Unit) = PlantLinks(back, backLabel, plant, room, propagation, edit, young, propagate, labels, breeding, story, family, roomMap, names, flowering, mentionPage, copyPlant)
}

@Composable
internal fun PlantPageRoute(app: StiklingApplication, plantId: String, active: ActiveRecords, revision: Long, links: PlantLinks,
    /** A photo to open full screen once the page is read, from All photos. Nothing happens if it isn't on this page. */
    openPhoto: String? = null,
    /** A diary entry to scroll to and mark once the page is read, from the lead-up of a problem. Nothing happens if it isn't on this page. */
    openEntry: String? = null,
) = key(plantId, active.copy(role = null).sheetOwner) {
    val sheet = rememberSaveable { mutableStateOf<String?>(null) }
    var token by rememberSaveable { mutableStateOf(Uuid.random().toString()) }
    val language = stringResource(R.string.today_language)
    // A role change keeps the draft for the same person but gets a model with the new permissions.
    val position = "${LocalFormPlace.current}|${LocalOpenForms.current?.top}"
    val model: PlantPageViewModel = viewModel(key = "plant-page|$position|$plantId|${active.space.id}|${active.hashCode()}|$language",
        factory = viewModelFactory { initializer { PlantPageViewModel(app, plantId, active, language,
            SheetCopy(SheetCopy.folder(app.noBackupFilesDir, active.person), token), sheet.value) } })
    // Returning to this page can reuse its model after the previous navigation state was dropped.
    SideEffect { token = model.copy.token }
    LifecycleStartEffect(model, revision) {
        model.refresh()
        onStopOrDispose {}
    }
    OnTimePassing(model, tick = model::timePassed)
    DisposableEffect(model) { onDispose(model::left) }
    val state by model.state.collectAsStateWithLifecycle()
    val photos = remember(active) { PagePhotos(app.media, active.space) { app.sync.fetchFullPhoto(active.space, it) } }
    val passOn = remember(active, plantId) {
        PassOnSetup(active.login != null, passOnLinks(app, active, plantId, false)) { passOnSynced(app, active) }
    }
    val days = state.page?.diary
    val growth = if (days == null) null else {
        val entries = remember(days) { days.flatMap { day -> day.entries.map { it.id } + day.lines.map { it.id } }.toSet() }
        rememberGrowthRow(CollectionView(active.space, revision), plantId, SubjectType.Plant, entries)
    }
    if ((sheet.value == "share" || sheet.value == "share-link") && state.page != null) {
        ShareSheet(active, plantId, false, onLink = sheet.value == "share-link") { sheet.value = null }
    }
    val mentions = rememberMentionSource(app, CollectionView(active.space, revision), plantId)
    val outgoing = remember(days) { days.orEmpty().flatMap { day -> day.entries.filterIsInstance<DiaryNote>().flatMap { it.mentions } } }
    val addPhoto = profilePhoto(PhotoTarget(active.space, SubjectType.Plant, plantId))
    WithNoteLinks(mentions, outgoing, active.canEdit, links.mentionPage) {
        val files = rememberProfileFiles(app, active, FileSubject.Plant, plantId, revision)
        CompositionLocalProvider(LocalProfileFiles provides files) {
            PlantPageScreen(state, active.canLog, language, photos, model, links, active.canEdit, active.space, sheet,
                growth = growth, openPhoto = openPhoto, openEntry = openEntry, addPhoto = addPhoto, passOn = passOn.takeIf { active.canEdit })
        }
    }
}

@Composable
internal fun PlantPageScreen(
    state: PlantPageState, canLog: Boolean, language: String, photos: PagePhotos, actions: PlantPageActions, links: PlantLinks,
    /** Measurements are records of their own, which only an editor can change. */
    canMeasure: Boolean = false, space: RecordSpace? = null,
    openSheet: MutableState<String?> = rememberSaveable { mutableStateOf<String?>(null) },
    growth: (@Composable ((String) -> Unit) -> Unit)? = null,
    /** A photo to open full screen once the page is read, from All photos. Nothing happens if it isn't on this page. */
    openPhoto: String? = null,
    /** A diary entry to scroll to and mark once the page is read. Nothing happens if it isn't on this page. */
    openEntry: String? = null,
    addPhoto: @Composable (Modifier) -> Unit = {},
    /** The offer to send whoever got it its history, with this phone's share link client. */
    passOn: PassOnSetup? = null,
) {
    // A refresh can remove the plant or change our access. The draft belongs to this visit.
    val drafts = rememberDrafts((actions as? PlantPageViewModel)?.copy)
    val opening = rememberSaveable { Uuid.random().toString() }
    val page = state.page
    val deleted = state.saved == JustSaved.Action(PlantAction.Delete)
    LaunchedEffect(deleted) { if (deleted) links.back() }
    // The page waits for a finger that is on Back when it is ready, or the button would be swapped and the tap lost
    val waitingBack = remember { MutableInteractionSource() }
    val backHeld by waitingBack.collectIsPressedAsState()
    when {
        state.phase == PlantPagePhase.Loading || backHeld -> Column(Modifier.fillMaxWidth()) {
            BackRow(null, links, back = waitingBack)
            CircularProgressIndicator(Modifier.padding(32.dp).align(Alignment.CenterHorizontally))
        }
        state.phase == PlantPagePhase.Failed || page == null && state.phase == PlantPagePhase.Ready -> Message(R.string.plant_page_failed, links, actions::retry)
        // It was just deleted here, or is about to be known to be, and then the page is left
        page == null && (state.busy || deleted) -> Column(Modifier.fillMaxWidth()) { BackRow(null, links) }
        page == null -> {
            val forms = LocalOpenForms.current
            val sheet = openSheet.value
            Message(R.string.plants_missing, links, null)
            if (sheet != null && drafts.canCopy(sheet) && actions is PlantPageViewModel) {
                val close = {
                    drafts.clear(sheet)
                    openSheet.value = null
                    if (sheet == "gone") actions.leaving(false) else actions.correcting(null)
                }
                GuardForm("plant-note|${actions.plantId}|$opening", space?.id.orEmpty(), makes = null,
                    unsaved = true, photos = false, leave = close)
                CopyDraft(drafts, sheet, SaveProblem.PlantGone, close)
            } else LaunchedEffect(forms) { forms?.run { close(top) } }
        }
        else -> Ready(page, state, canLog, language, photos, actions, links, canMeasure, space, openSheet, drafts, opening, addPhoto, growth, openPhoto, openEntry, passOn)
    }
}

@Composable
private fun CopyDraft(drafts: Drafts, sheet: String, problem: SaveProblem?, close: () -> Unit) {
    val title = when (sheet) {
        "gone" -> R.string.plant_form_gone_what_group
        "note" -> R.string.act_note_title
        else -> R.string.plant_page_correct
    }
    Sheet(stringResource(title), stringResource(R.string.plant_page_save), false, false, problem, close, {}, changed = true) {
        if (problem == null) ProblemLine(stringResource(R.string.plant_page_missing_original))
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (sheet) {
                    "gone" -> drafts.departure?.let { form ->
                        Text(LeavingWords(LocalResources.current, form.danish).describe(form.copy(values = form.changes)))
                    }
                    "note" -> {
                        Text(drafts.note.text)
                        drafts.note.day?.let { Text(it) }
                        DraftMeasurements(drafts.note.measure)
                    }
                    else -> CorrectionValues(drafts.changes(sheet.substringAfter(':')))
                }
            }
        }
    }
}

private fun JsonObject.measureDraft() = get("measure")?.let { Json.decodeFromJsonElement<MeasureDraft>(it) } ?: MeasureDraft()

@Composable
private fun CorrectionValues(changes: JsonObject) {
    fun value(key: String) = changes[key]?.jsonPrimitive?.contentOrNull
    (value("text") ?: value("notes"))?.let { Text(it) }
    value("day")?.let { Text(it) }
    changes["bringBack"]?.let { DraftReminder(Json.decodeFromJsonElement<BringBackChoice>(it)) }
    DraftMeasurements(changes.measureDraft())
    val labels = mapOf(
        "moisture" to R.string.plant_page_moisture, "level" to R.string.plant_page_how_full,
        "ec" to R.string.plant_page_ec_label, "ph" to R.string.plant_page_ph_label,
    )
    for ((key, label) in labels) value(key)?.let { Text("${stringResource(label)}  $it") }
    value("water")?.let {
        val unit = if (value("millilitres") == "true") "ml" else "L"
        Text("${stringResource(R.string.plant_page_water, unit)}  $it")
    }
    value("harvest")?.let {
        val label = when (value("harvestUnit")) {
            "Grams" -> stringResource(R.string.plant_page_harvest_amount, stringResource(R.string.plant_page_grams))
            "Pieces" -> stringResource(R.string.plant_page_harvest_amount, stringResource(R.string.plant_page_pieces))
            else -> stringResource(R.string.plant_page_harvest_amount_only)
        }
        Text("$label  $it")
    }
}

@Composable
private fun Message(message: Int, links: PlantLinks, retry: (() -> Unit)?) {
    Column(Modifier.widthIn(max = 660.dp).fillMaxWidth()) {
        BackRow(null, links)
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(message))
            if (retry != null) Button(retry, Modifier.heightIn(min = 48.dp), shape = ControlShape) { Text(stringResource(R.string.plants_retry)) }
        }
    }
}

@Composable
private fun Ready(
    page: PlantPage, state: PlantPageState, canLog: Boolean, language: String, photos: PagePhotos, actions: PlantPageActions, leads: PlantLinks,
    canMeasure: Boolean, space: RecordSpace?, openSheet: MutableState<String?>, drafts: Drafts, opening: String, addPhoto: @Composable (Modifier) -> Unit,
    growth: (@Composable ((String) -> Unit) -> Unit)?,
    openPhoto: String?,
    openEntry: String?,
    passOn: PassOnSetup?,
) {
    val resources = LocalResources.current
    val inches = LocalUnits.current.inches
    val text = remember(resources, language, inches) { DiaryText(resources, language, inches) }
    val names = remember(resources, language) { SubjectNames(resources) }
    val name = names.plant(page.row.plant).text
    val today = state.today
    val harvest = remember(page, today) { page.harvestOn(today) }

    val large = largeText()

    // The open sheet: "note", "care", or "correct" and "delete" with the id of the entry
    var sheet by openSheet
    var viewer by rememberSaveable { mutableStateOf<String?>(null) }
    // A photo asked for from All photos opens once the page is read, and not again once it is closed,
    // so a closed viewer stays closed through a turn of the phone
    var photoOpened by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(openPhoto) {
        val wanted = openPhoto ?: return@LaunchedEffect
        if (photoOpened == wanted) return@LaunchedEffect
        photoOpened = wanted
        // As on the web, nothing happens when the photo isn't on this page
        if (page.row.pictures.any { it.id == wanted } || page.row.references.any { it.id == wanted }) viewer = wanted
    }
    val acting = rememberActionDraft()
    val unsaved = rememberUnsaved()
    // A note and care stay when their sheet is closed, so it is the way back from the page that would lose them
    // The same plant can be open twice in a stack of pages, each with its own text
    val formId = "plant-note|${page.row.plant.id}|$opening"
    val typed = drafts.isUnsaved || sheet == "gone" && drafts.isLeavingChanged && leads.edit == null
    var sent by rememberSaveable { mutableStateOf<String?>(null) }
    val sending = state.busy && sent != null
    val forms = LocalUnsavedForms.current
    // While it is being saved there is nothing to ask about yet, as in the forms
    val leavePage = {
        if (typed && sending) Unit else if (forms == null) leads.back() else forms.ask({ form, _ -> form.id == formId }, leads.back)
    }
    val links = leads.goingBack(leavePage)
    BackHandler(enabled = typed, onBack = leavePage)
    var writes by rememberSaveable { mutableIntStateOf(0) }
    // The entry being corrected was deleted elsewhere, and what was typed went with it
    var lost by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.writes) {
        if (state.writes > writes) lost = false
        // Only the form that was sent closes. One that was opened while another tap was being saved stays.
        if (state.writes > writes && sent != null) {
            drafts.clear(sent!!)
            // One write goes at a time, so it is the last one that was put there
            unsaved.value.lastOrNull { it.sheet == sent }?.let { unsaved.value -= it }
            if (sheet == sent) sheet = null
            val saved = state.saved as? JustSaved.Action
            if (saved?.action?.leadsToGone() == true) state.departure?.let { stored ->
                drafts.leaving(stored.to(PlantStatus.Died).pick("leftBecause", "Culled"))
                sheet = "gone"
            }
            // Giving it away or selling it offers to send its history right away, as on the web
            if (state.saved == JustSaved.Status && state.departure?.status in listOf(PlantStatus.GivenAway, PlantStatus.Sold) &&
                passOn != null) sheet = "passon"
            sent = null
            if (sheet == null) saved?.singleChild?.let(links.plant)
        }
        writes = state.writes
    }
    LaunchedEffect(state.problem, state.refusal) { if (state.problem != null) sent = null }
    // Nothing is on its way while it asks which version to keep
    // Answered and sent again it still has its question until it is saved, also when the phone is turned meanwhile
    LaunchedEffect(actions.question.times, state.busy) { if (actions.question.question != null && !state.busy) sent = null }
    val corrected = sheet?.takeIf { it.startsWith("correct:") }?.substringAfter(':')
    LaunchedEffect(corrected, actions) { actions.correcting(corrected) }
    LaunchedEffect(sheet, actions) { actions.leaving(sheet == "gone" && links.edit != null) }
    fun open(name: String) {
        lost = false
        actions.question.clear()
        actions.messageSeen()
        sheet = name
    }
    fun send(write: () -> Unit) {
        sent = sheet
        write()
    }

    var checkDraft by rememberSaveable(stateSaver = nameCheckDraftSaver) { mutableStateOf(NameCheckDraft()) }
    val openCheck = {
        checkDraft = NameCheckDraft(day = today.toString())
        open("namecheck")
    }

    val close = {
        // What was typed for the diary stays until it is saved. The other sheets start over, but not while one is being
        // saved, since that can still fail.
        if (!state.busy) sheet?.let { closed ->
            if (closed != "note" && closed != "care") drafts.clear(closed)
            unsaved.value = unsaved.value.filterNot { it.isFor(closed, acting.value.step) }
        }
        sheet = null
        actions.question.clear()
        actions.messageSeen()
    }
    val doing = PlantDoing(page, state, text, names, language == "da", links, actions, acting, unsaved, show = ::open, sending = ::send,
        close = close, leave = { sheet = null })

    val historyList = rememberLazyListState()
    val (selectedEntry, historyJump) = rememberHistoryJump(page.row.plant.id)
    // A diary entry asked for from the lead-up of a problem is scrolled to and marked once the page is read.
    // It isn't done again once it has been done, so a turn of the phone keeps it where it was.
    var entryOpened by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(openEntry, page) {
        val wanted = openEntry ?: return@LaunchedEffect
        if (entryOpened == wanted) return@LaunchedEffect
        entryOpened = wanted
        // Nothing happens when the entry isn't on this page
        val after = historyItemsAfter(page.diary, wanted) ?: return@LaunchedEffect
        // The diary is the last part of the list, so its day is counted from the end
        var total = historyList.layoutInfo.totalItemsCount
        var tries = 0
        while (total == 0 && tries++ < 30) {
            withFrameNanos { }
            total = historyList.layoutInfo.totalItemsCount
        }
        val at = total - 1 - after
        if (at >= 0) historyJump.to(wanted) { historyList.scrollToItem(at) }
    }
    val diaryActions = DiaryActions({ viewer = it }, correct = { open("correct:${it.id}") }, delete = { open("delete:${it.id}") },
        openLink = { link -> when (link.kind) {
            DiaryLinkKind.Plant -> links.plant(link.id)
            DiaryLinkKind.Propagation -> links.propagation(link.id)
            DiaryLinkKind.PestCase -> links.mentionPage("mapcase:${link.id}")
        } }, selected = selectedEntry, openShelf = { photo ->
            links.mentionPage(markedShelfRoute(photo, SubjectType.Plant, page.row.plant.id))
        })
    // One that is potted with another, or lives elsewhere, can't leave the collection from here
    val canMark = page.row.active || page.row.status.let { it != null && it != PlantStatus.Active }
    val bar = Bar(
        canLog = canLog, canCare = page.row.active, busy = state.busy,
        kind = WateringForms.doneKind(page.form),
        done = page.diary.firstOrNull { it.day == today }?.entries.orEmpty().any { it is DiaryCare && it.isWatering },
        menu = { doing.open("menu") }.takeIf { links.edit != null || links.story != null },
        note = { open("note") }, care = { open("care") }, water = { actions.water(WateringForms.doneKind(page.form)) },
    )

    // What isn't saved is asked about before the page is left
    GuardForm(formId, space?.id.orEmpty(), makes = null, unsaved = typed, photos = false,
        leave = {
            drafts.clearDiary()
            sheet = null
        }, saving = sending)

    // Outside the lists, so a turn of the phone and a hidden card don't take the sheets with them
    val promises = rememberPromises(PromiseOf.Plant, page.row.plant.id, asksCount = false,
        showWhenEmpty = doing.standing?.spare != null && page.row.active)
    PromisesSheets(promises)
    val growing = rememberGrowing(SubjectType.Plant, page.row.plant.id)
    GrowingSheets(growing, checkName = openCheck.takeIf { links.edit != null && state.nameChecks?.needsChecking == true })
    val identify = if (page.row.plant.status == PlantStatus.Active && links.edit != null) {
        app.stikling.identify.profileIdentification(page.row.plant)
    } else null

    val reference = stringResource(R.string.plant_page_reference)
    val careYear = remember(page, today) { careCalendar(page.diary, today) }
    fun LazyListScope.careCalendarRow() {
        if (careYear != null) item(key = "care-calendar") {
            PlantCareYear(careYear, "${space?.id}|${page.row.plant.id}|$opening")
        }
    }

    fun LazyListScope.references() {
        if (page.row.references.isNotEmpty()) item(key = "references") {
            ReferencePhotos(page.row.references, reference, name, photos, Modifier.padding(top = 16.dp)) { viewer = it }
        }
    }

    fun LazyListScope.growthCurve() {
        // The place is kept while the curve is read, so a saved scroll position still points at the same day
        item(key = "growth-curve") {
            if (growth == null) Spacer(Modifier.height(1.dp)) else growth { id ->
                // The curve immediately precedes the diary heading in both layouts.
                val base = historyList.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "growth-curve" }?.index
                val offset = historyEntryOffset(page.diary, page.unreadable > 0, today, id)
                if (base != null && offset != null) historyJump.to(id) { historyList.scrollToItem(base + offset) }
            }
        }
    }

    val pastProblems = closedProblemRows(page, space?.id)
    val mentionedIn = mentionedInRows()
    val shown = if (lost) state.copy(saved = null, problem = state.problem ?: SaveProblem.Gone) else state
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        if (maxWidth >= 720.dp) Row(Modifier.widthIn(max = 1240.dp).fillMaxSize().padding(horizontal = 12.dp)) {
            LazyColumn(Modifier.weight(0.42f), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 32.dp)) {
                profile(page, today, harvest, text, names, photos, links, bar, large, wide = true, doing, addPhoto, identify, state.nameChecks, openCheck, growing) { viewer = it }
                item(key = "flowering") { FloweringCard(growing, links.flowering, Modifier.padding(top = 16.dp)) }
                item(key = "leaves") { LeafCard(growing, Modifier.padding(top = 16.dp)) }
                pastProblems()
                item(key = "promises") {
                    PromisesCard(promises, Modifier.padding(top = 16.dp))
                }
                item(key = "profile-files") { LocalProfileFiles.current?.card?.invoke() }
                mentionedIn()
            }
            LazyColumn(Modifier.weight(0.58f), state = historyList, contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 32.dp)) {
                if (canLog) item(key = "actions") {
                    Column(Modifier.widthIn(max = 520.dp).padding(bottom = 16.dp)) {
                        StatusLine(shown, page, sheet == null, text, actions)
                        ActionRow(bar, page, text)
                    }
                }
                references()
                careCalendarRow()
                growthCurve()
                item(key = "diary") { DiaryHeading() }
                diary(page, today, text, name, photos, diaryActions, canLog)
            }
        } else Column(Modifier.widthIn(max = 660.dp).fillMaxSize()) {
            LazyColumn(Modifier.weight(1f), historyList, PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
                profile(page, today, harvest, text, names, photos, links, bar, large, wide = false, doing, addPhoto, identify, state.nameChecks, openCheck, growing) { viewer = it }
                item(key = "flowering") { FloweringCard(growing, links.flowering, Modifier.padding(top = 16.dp)) }
                item(key = "leaves") { LeafCard(growing, Modifier.padding(top = 16.dp)) }
                pastProblems()
                item(key = "promises") {
                    PromisesCard(promises, Modifier.padding(top = 16.dp))
                }
                item(key = "profile-files") { LocalProfileFiles.current?.card?.invoke() }
                mentionedIn()
                references()
                careCalendarRow()
                growthCurve()
                item(key = "diary") { DiaryHeading() }
                diary(page, today, text, name, photos, diaryActions, canLog)
            }
            if (canLog) Surface {
                Column {
                    HorizontalDivider()
                    StatusLine(shown, page, sheet == null, text, actions, Modifier.padding(start = 16.dp, end = 8.dp))
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { ActionRow(bar, page, text) }
                }
            }
        }
    }

    viewer?.let { id ->
        val others = page.row.references.any { it.id == id }
        val row = if (others) page.row.references else page.row.pictures
        // It closes itself when the photo is gone, unless something was being written about it
        PhotoViewer(row, id, name, text, photos,
            reference.takeIf { others }, owner = RecordKey(photos.space, "plants", page.row.plant.id), onPage = { viewer = it }) { viewer = null }
    }
    // A write can't be sent twice, and one that is on its way keeps the form until it is known how it went
    val busy = state.busy
    val which = sheet ?: return
    which.notLoggedTarget()?.let { period ->
        NotLoggedPeriodSheet(period, page.row.plant.id, space?.id.orEmpty(), opening, today,
            canEdit = canMeasure && links.edit != null, close = close, write = actions::changeNotLogged)
        return
    }
    val id = which.substringAfter(':', "")
    val here = remember(page, id) { if (id.isEmpty()) null else page.diary.firstNotNullOfOrNull { day -> day.entries.find { it.id == id } } }
    // One that was deleted elsewhere stays while something is typed in it, and saving asks whether it is to come back
    val kept = state.correcting?.takeIf { here == null && id == corrected && it.entry.id == id && drafts.isCorrected(id) }
    // Wait for the original record before accepting edits that may need it after sync.
    val refused = !canLog || here?.canChange == false || here is DiaryNote && !here.canCorrect ||
        !canMeasure && drafts.changes(id).measureDraft().isChanged
    if (!refused && corrected != null && here != null && actions is PlantPageViewModel && state.correcting?.entry?.id != id) return
    val entry = here ?: kept?.entry
    // A small draft can survive in the activity after both files holding the original were lost.
    // Without that original, saving would treat a newer version as the one the person edited.
    val missingOriginal = corrected != null && !drafts.shown(id).keys.containsAll(drafts.changes(id).keys)
    when {
        corrected != null && drafts.isCorrected(id) && actions is PlantPageViewModel &&
            (refused || missingOriginal || entry == null) -> {
            CopyDraft(drafts, which, when {
                refused -> SaveProblem.Refused
                missingOriginal -> null
                else -> SaveProblem.Gone
            }, close)
        }
        which == "gone" && (links.edit == null || !canMark) && drafts.isLeavingChanged ->
            CopyDraft(drafts, which, SaveProblem.Refused, close)
        which == "note" && drafts.canCopy(which) && (!canLog || !canMeasure && drafts.note.measure.isChanged) ->
            CopyDraft(drafts, which, SaveProblem.Refused) {
                drafts.clear(which)
                close()
            }
        which == "note" && canLog -> {
            // The entry's id is made with the sheet and kept with the text, so a note sent twice is saved once
            if (drafts.note.id.isEmpty()) SideEffect { drafts.note = drafts.note.copy(id = Uuid.random().toString()) }
            NoteSheet(drafts.note.text, drafts.note.date, today, text, busy, state.problem,
                { words, day -> drafts.note = drafts.note.copy(text = words, day = day?.toString()) }, close,
                measures = if (!canMeasure) null else rememberMeasureBoxes(page.ownMeasureKinds, emptyList(), drafts.note.measure) {
                    drafts.note = drafts.note.copy(measure = it)
                }, space = space, bringBack = drafts.note.bringBack,
                changeBringBack = { drafts.note = drafts.note.copy(bringBack = it) }, picked = drafts.note.mentions,
                pick = { words, picked -> drafts.note = drafts.note.copy(text = words, mentions = picked) }) {
                send {
                    actions.addNote(drafts.note.text, drafts.note.date ?: today,
                        if (canMeasure) drafts.note.measure else MeasureDraft(), drafts.note.id, drafts.note.bringBack, drafts.note.mentions)
                }
            }
        }
        which == "care" && canLog && page.row.active -> {
            // Keep the opening independent of the current civil day. A deliberately edited draft is a new entry.
            val careOpening = rememberSaveable(page.row.plant.id) { Uuid.random().toString() }
            val form = drafts.care ?: CareForm.new(page, language == "da")
            CareSheet(form, page, today, text, busy, state.problem, { drafts.changeCare(form, it) }, close, actions.addCareKind) {
                send {
                    val submitted = form.submissionTicket(careOpening)
                    val level = form.level
                    if (form.isReservoir && level != null) actions.logReservoir(level, form.day ?: today, form.notes, submitted)
                    else actions.logCare(form.entry(today), submitted)
                }
            }
        }
        which.startsWith("correct:") && canLog && entry is DiaryNote && entry.canCorrect -> {
            val stored = NoteDraft.of(entry, page.dayOf(entry) ?: kept?.day)
            val changes = drafts.changes(id)
            val note = changes.over(stored, NoteDraft.serializer())
            fun keep(now: NoteDraft) = drafts.correct(id, stored, now, NoteDraft.serializer())
            fun save() = send {
                // The day the sheet shows, also when the entry has got another day elsewhere
                val back = note.bringBack.takeIf { "bringBack" in changes }?.resolve(note.date ?: today, today)
                actions.correctNote(entry.id, if (canMeasure) note.measure else MeasureDraft(),
                    { now -> BringBackChoice.of(if ("bringBack" in changes) back else now.comesBackOn) }, drafts.shownNote(id),
                    note.mentions.takeIf { "mentions" in changes }) { now, day ->
                    changes.over(NoteDraft.of(now, day), NoteDraft.serializer()).let { it.text to (it.date ?: today) }
                }
            }
            val boxes = if (!canMeasure) null else rememberMeasureBoxes(page.ownMeasureKinds, entry.measures, note.measure) {
                keep(note.copy(measure = it))
            }
            val line = if (entry.isMeasured) measureLine(entry.measures) ?: text.body(entry) else null
            CorrectNoteSheet(entry.isMeasured, entry.photos.isNotEmpty(), line, note.text, note.date ?: today, today, text, busy,
                state.problem,
                { words, day -> keep(note.copy(text = words, day = day.toString())) },
                // Opening the boxes changes nothing
                note.copy(measure = note.measure.copy(open = null)) != stored, close, boxes, space,
                note.bringBack.takeIf {
                    staysNote(entry.kind, note.text, note.text != stored.text || note.date != stored.date, canMeasure)
                }, entry.comesBackOn,
                { keep(note.copy(bringBack = it)) }, newer = {
                    NewerVersion(actions.question, NoteWords(LocalResources.current, text, today, note.measure, page.ownMeasureKinds, entry.measures),
                        !busy, ::save, close, goneNote = stringResource(R.string.newer_gone_photos).takeIf { entry.photos.isNotEmpty() })
                }, asks = actions.question.question != null, picked = note.mentions,
                pick = { words, picked -> keep(note.copy(text = words, mentions = picked)) }, submit = ::save)
        }
        which.startsWith("correct:") && canLog && entry is DiaryCare && entry.canChange -> {
            // The numbers are read in the language the sheet opened with, also when the language changes
            val openedInDanish = rememberSaveable(id) { language == "da" }
            val stored = CareForm.of(entry, openedInDanish)
            val changes = drafts.changes(id)
            val form = changes.over(stored, CareForm.serializer())
            val before = drafts.shown(id)
            fun JsonObject.onto(now: DiaryCare) = over(CareForm.of(now, openedInDanish), CareForm.serializer()).entry(today)
            fun save() = send { actions.correctCare(entry.id, { before.onto(it) }) { changes.onto(it) } }
            CorrectCareSheet(entry, form, page, today, text, busy, state.problem, { drafts.correct(id, stored, it, CareForm.serializer()) }, close,
                newer = {
                    NewerVersion(actions.question, CareWords(LocalResources.current, text, today), !busy, ::save, close)
                }, submit = ::save)
        }
        which.startsWith("delete:") && entry != null && entry.canChange -> DeleteDialog(stringResource(when {
            entry is DiaryCare -> R.string.plant_page_delete_confirm_care
            entry is DiaryNote -> deleteQuestion(entry.kind, entry.photos.isNotEmpty(), links.edit != null)
            else -> R.string.plant_page_delete_confirm
        }), busy, state.problem, close) {
            send { actions.delete(entry) }
        }
        which == "share" || which == "share-link" -> Unit
        which == "passon" -> if (passOn == null) {
            LaunchedEffect(which) { sheet = null }
        } else {
            LoadOffers(doing)
            PassOnSheet(close) {
                PassOnPanel(signedIn = passOn.signedIn, carriedNote = doing.offers?.carriedNote, links = passOn.links,
                    sync = passOn.sync, addNote = { note -> actions.nameNote(note) }, close = close,
                    onChangePage = { close(); open("share-link") })
            }
        }
        which == "describe" -> key(space?.id, page.row.plant.id) {
            PlantDescribeSheet(page, today, text, names, language, space?.id, actions::describe, { open("menu") }, close)
        }
        which == "menu" && links.edit == null && links.story != null ->
            MenuSheet("menu", R.string.plant_form_actions, doing) { PlantReaderMenuRows(doing) }
        isAction(which) && links.edit != null -> if (which.startsWith("act:")) PlantActionSheet(which, doing) else PlantActionsMenu(which, doing, state.departure?.takeIf { canMark }?.let { stored ->
            PlantLeaving({ status ->
                // One that was sent and not saved is gone on with
                val same = (drafts.departure?.status == PlantStatus.Died) == (status == PlantStatus.Died)
                if (!drafts.leavingSent || !same) drafts.leaving(stored.to(status))
                open("gone")
            }) { close(); actions.setStatus(PlantDeparture.back) }
        })
        which == "gone" && links.edit != null && canMark && drafts.departure != null -> drafts.departure?.let { form ->
            fun save() {
                drafts.leavingSent = true
                send { actions.leave(form) }
            }
            GoneSheet(form, busy, state.problem, { drafts.departure = it }, drafts.isLeavingChanged, close, newer = {
                NewerVersion(actions.question, LeavingWords(LocalResources.current, language == "da"), !busy, ::save, close)
            }, submit = ::save)
        }
        which == "namecheck" && links.edit != null && state.nameChecks?.needsChecking == true -> {
            val checkOpening = rememberSaveable(page.row.plant.id) { Uuid.random().toString() }
            NameCheckSheet(checkDraft, page.row.pictures, name, photos, today, text, busy, state.problem,
                { checkDraft = it }, close) {
                send { actions.checkName(checkDraft.date ?: today, checkDraft.how, checkDraft.photoId,
                    submissionKey(checkOpening, Json.encodeToString(checkDraft))) }
            }
        }
        else -> LaunchedEffect(which) {
            lost = entry == null && drafts.isCorrected(id)
            if (which.startsWith("correct:")) drafts.clear(which)
            sheet = null
        }
    }
}

private fun PlantPage.dayOf(entry: DiaryEntry) = diary.find { day -> day.entries.any { it.id == entry.id } }?.day

@Serializable
private data class NoteDraft(
    val text: String = "", val day: String? = null, val measure: MeasureDraft = MeasureDraft(),
    /** The id the entry of a new note gets. Empty in a correction. */
    val id: String = "",
    val bringBack: BringBackChoice = BringBackChoice(),
    /** The picked records, including raw mentions whose targets aren't on the phone. */
    val mentions: List<JsonObject> = emptyList(),
    val measures: Map<String, String> = emptyMap(),
) {
    /** Null is today, also when midnight passes while the note is written. */
    val date get() = day?.let(LocalDate::parse)

    companion object {
        // The line of an entry of measurements is written by the app
        fun of(entry: DiaryNote, day: LocalDate?) = NoteDraft(entry.text.takeUnless { entry.isMeasured }.orEmpty(), day?.toString(),
            bringBack = BringBackChoice.of(entry.comesBackOn), mentions = entry.mentions,
            measures = entry.measures.associate { it.key to it.value.content })
    }
}

private val every = Json { encodeDefaults = true }

/** A number says nothing without its unit, so they are changed together. */
private val inOneUnit = listOf(listOf("water", "millilitres"), listOf("harvest", "harvestUnit")).flatMap { pair -> pair.map { it to pair } }.toMap()

private fun <T> fields(form: T, kind: KSerializer<T>) = every.encodeToJsonElement(kind, form).jsonObject

/** The entry as it is [stored], with these changes in it. */
private fun <T> JsonObject.over(stored: T, kind: KSerializer<T>): T =
    if (isEmpty()) stored else every.decodeFromJsonElement(kind, JsonObject(fields(stored, kind) + this))

/** What is typed. A note and care stay when the sheet is closed or the phone is turned, until they are saved. */
private class Drafts(
    note: MutableState<NoteDraft>, care: MutableState<String>, careBefore: MutableState<String>, corrections: MutableState<Map<String, JsonObject>>,
    shown: MutableState<Map<String, JsonObject>>,
    departure: MutableState<String>, opened: MutableState<String>, leavingSent: MutableState<Boolean>,
) {
    private var savedDeparture by departure
    private var cachedDepartureRaw: String? = null
    private var cachedDeparture: PlantDeparture? = null
    var departure: PlantDeparture?
        get() {
            val raw = savedDeparture
            if (raw != cachedDepartureRaw) {
                cachedDeparture = raw.ifEmpty { null }?.let { Json.decodeFromString(it) }
                cachedDepartureRaw = raw
            }
            return cachedDeparture
        }
        set(value) {
            val encoded = value?.let { Json.encodeToString(it) }.orEmpty()
            cachedDeparture = value
            cachedDepartureRaw = encoded
            savedDeparture = encoded
        }
    private var openedDeparture by opened
    val isLeavingChanged get() = savedDeparture != openedDeparture

    /** How the plant left was sent, and isn't saved yet. */
    var leavingSent by leavingSent

    /** How a plant left starts over each time its sheet opens. */
    fun leaving(form: PlantDeparture) {
        leavingSent = false
        departure = form
        openedDeparture = savedDeparture
    }

    var note by note
    /** Something typed for a note, care or a correction that isn't saved. */
    val isUnsaved get() = note.text.isNotBlank() || note.measure.hasInput || corrections.keys.any(::isCorrected) ||
        care.let { it != null && it.withoutChoicesOfView() != careBefore()?.withoutChoicesOfView() }

    /** Opening the boxes changes nothing. */
    fun isCorrected(id: String) = changes(id).let { changes ->
        changes.keys.any { it != "measure" } || changes.measureDraft().isChanged
    }

    fun canCopy(sheet: String) = when {
        sheet == "gone" -> isLeavingChanged && departure != null
        sheet == "note" -> note.text.isNotBlank() || note.measure.isChanged
        sheet.startsWith("correct:") -> isCorrected(sheet.substringAfter(':'))
        else -> false
    }

    fun clearDiary() {
        note = NoteDraft()
        clearCare()
        corrections = emptyMap()
        shown = emptyMap()
    }
    /** What was changed in each entry that is being corrected, by the entry's id and the name of the field. */
    private var corrections by corrections
    /** What the sheet showed of each of those before it was changed. The entry can be changed elsewhere since. */
    private var shown by shown
    private var savedCare by care
    /** The form as it was before anything was changed in it. The page can suggest something else since. */
    private var savedCareBefore by careBefore
    private var cachedCareRaw: String? = null
    private var cachedCare: CareForm? = null
    private var cachedCareBeforeRaw: String? = null
    private var cachedCareBefore: CareForm? = null

    val care: CareForm?
        get() {
            val raw = savedCare
            if (raw != cachedCareRaw) {
                cachedCare = read(raw)
                cachedCareRaw = raw
            }
            return cachedCare
        }

    private fun careBefore(): CareForm? {
        val raw = savedCareBefore
        if (raw != cachedCareBeforeRaw) {
            cachedCareBefore = read(raw)
            cachedCareBeforeRaw = raw
        }
        return cachedCareBefore
    }

    /** The sheet showed [before] and now shows it as [now]. */
    fun changeCare(before: CareForm, now: CareForm) {
        if (savedCare.isEmpty()) {
            val encodedBefore = Json.encodeToString(before)
            cachedCareBefore = before
            cachedCareBeforeRaw = encodedBefore
            savedCareBefore = encodedBefore
        }
        val encodedNow = Json.encodeToString(now)
        cachedCare = now
        cachedCareRaw = encodedNow
        savedCare = encodedNow
    }

    private fun clearCare() {
        cachedCare = null
        cachedCareRaw = ""
        cachedCareBefore = null
        cachedCareBeforeRaw = ""
        savedCare = ""
        savedCareBefore = ""
    }

    private fun read(saved: String): CareForm? = saved.ifEmpty { null }?.let { Json.decodeFromString(it) }

    fun changes(id: String) = corrections[id] ?: JsonObject(emptyMap())

    /** The entry is [stored] and the sheet shows it as [now]. A field that is as it is stored isn't changed, also when it was. */
    fun <T> correct(id: String, stored: T, now: T, kind: KSerializer<T>) {
        val before = fields(stored, kind)
        val after = fields(now, kind)
        val changed = after.keys.filter { after[it] != before[it] }.flatMap {
            if ("mentions" in before && (it == "text" || it == "mentions")) listOf("text", "mentions") else inOneUnit[it] ?: listOf(it)
        }.distinct()
        // A text that is changed only now was the one that is stored until now
        val isKnown = ("text" in changes(id)) == ("text" in changed)
        val was = JsonObject(shown(id).filterKeys { isKnown || it != "text" && it != "mentions" })
        corrections += id to JsonObject(changed.associateWith(after::getValue))
        // A note without text doesn't come back, so changing the text can take that day away, and the day needs the text
        val at = buildSet {
            addAll(changed)
            if (changed.isEmpty() || "bringBack" !in before) return@buildSet
            // An entry needs a text or a measurement, so another change can need what the sheet shows of them
            addAll(listOf("text", "mentions", "measures"))
            if ("text" in changed) add("bringBack")
        }
        shown += id to JsonObject(at.associateWith { was[it] ?: before.getValue(it) })
    }

    fun shown(id: String) = shown[id] ?: JsonObject(emptyMap())

    fun shownNote(id: String) = shown(id).let { was ->
        val note = was.over(NoteDraft(), NoteDraft.serializer())
        val isTyped = "text" in changes(id)
        NoteShown(note.text.takeIf { isTyped && "text" in was }, note.date.takeIf { "day" in was }, note.bringBack.takeIf { "bringBack" in was },
            note.text.takeIf { !isTyped && "text" in was }, note.mentions.takeIf { "mentions" in was }, note.measures.takeIf { "measures" in was })
    }

    fun clear(sheet: String) {
        if (sheet == "note") note = NoteDraft()
        if (sheet == "care") clearCare()
        if (sheet.startsWith("correct:")) {
            corrections -= sheet.substringAfter(':')
            shown -= sheet.substringAfter(':')
        }
        if (sheet == "gone") {
            leavingSent = false
            departure = null
            openedDeparture = ""
        }
    }
}

@Composable
private fun rememberDrafts(copy: SheetCopy?): Drafts {
    fun edits(part: String) = Saver<Map<String, JsonObject>, String>(
        save = { values -> Json.encodeToString(values).let { if (copy == null) it else copy.saveText(part, it).orEmpty() } },
        restore = { saved ->
            val text = if (copy == null) saved else copy.readText(part, saved)
            text?.let { runCatching { Json.decodeFromString<Map<String, JsonObject>>(it) }.getOrNull() }.orEmpty()
        },
    )
    // A long note can now have many raw links. Use the same small-state / private-file path as corrections.
    val noteSaver = Saver<NoteDraft, String>(
        save = { draft -> Json.encodeToString(draft).let { if (copy == null) it else copy.saveText("note", it) } },
        restore = { saved -> (if (copy == null) saved else copy.readText("note", saved))?.let {
            runCatching { Json.decodeFromString<NoteDraft>(it) }.getOrNull()
        } },
    )
    val note = rememberSaveable(stateSaver = noteSaver) { mutableStateOf(NoteDraft()) }
    val care = rememberSaveable { mutableStateOf("") }
    val careBefore = rememberSaveable { mutableStateOf("") }
    val corrections = rememberSaveable(stateSaver = edits("changes")) { mutableStateOf(emptyMap()) }
    val shown = rememberSaveable(stateSaver = edits("shown")) { mutableStateOf(emptyMap()) }
    fun leaving(part: String) = Saver<String, String>(
        save = { if (copy == null) it else copy.saveText(part, it).orEmpty() },
        restore = { if (copy == null) it else copy.readText(part, it).orEmpty() },
    )
    val departure = rememberSaveable(stateSaver = leaving("departure")) { mutableStateOf("") }
    val opened = rememberSaveable(stateSaver = leaving("before")) { mutableStateOf("") }
    val leavingSent = rememberSaveable { mutableStateOf(false) }
    return remember { Drafts(note, care, careBefore, corrections, shown, departure, opened, leavingSent) }
}

/** The way back and the plant's place on one line above its name, with the buttons for changing the plant at the end. */
@Composable
private fun BackRow(row: PlantRow?, links: PlantLinks, menu: (() -> Unit)? = null, back: MutableInteractionSource? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(links.back, Modifier.offset(x = (-12).dp), interactionSource = back) {
            Icon(painterResource(R.drawable.ic_chevron_left), stringResource(links.backLabel), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (row == null) return@Row
        Place(row, links, Modifier.weight(1f))
        links.edit?.let {
            IconButton(it) { Icon(painterResource(R.drawable.ic_edit), stringResource(R.string.plant_form_edit), tint = MaterialTheme.colorScheme.primary) }
        }
        if (links.edit == null) links.labels?.let { print ->
            IconButton(print) {
                Icon(painterResource(R.drawable.ic_tag), stringResource(R.string.label_selection_print_label))
            }
        }
        if (menu != null) IconButton(menu, Modifier.offset(x = 8.dp)) {
            Icon(painterResource(R.drawable.ic_dots), stringResource(R.string.plant_form_actions), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun Place(row: PlantRow, links: PlantLinks, modifier: Modifier) {
    Box(modifier) {
        val place = row.location ?: return@Box
        val spoken = stringResource(R.string.plant_page_place, place)
        val placeId = row.plant.placeId
        Row(Modifier.fillMaxWidth().offset(x = (-8).dp).heightIn(min = 48.dp)
            .then(if (placeId == null) Modifier else Modifier.clickable(role = Role.Button) { links.room(placeId) })
            .clearAndSetSemantics {
                contentDescription = spoken
                if (placeId != null) onClick { links.room(placeId); true }
            }, verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_place), null, Modifier.size(iconSize(18)), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Meta(place, Modifier.padding(start = 6.dp))
        }
    }
}

private fun LazyListScope.profile(
    page: PlantPage, today: LocalDate, harvest: PlantHarvest?, text: DiaryText, names: SubjectNames, photos: PagePhotos, links: PlantLinks, bar: Bar,
    large: Boolean, wide: Boolean, doing: PlantDoing, addPhoto: @Composable (Modifier) -> Unit,
    identify: (@Composable () -> Unit)?, checks: NameCheckHistory?, openCheck: () -> Unit, growing: Growing,
    openPhoto: (String) -> Unit,
) {
    val row = page.row
    item(key = "name") {
        Column(Modifier.padding(bottom = 14.dp)) {
            BackRow(row, links, bar.menu)
            Name(row, names, doing)
            EverydayName(row.plant)
            ProfileGenerationLine(page.generation)
            RecentChanges(page, today)
            if (row.plant.inCollection) FloweringBadge(growing, Modifier.padding(top = 8.dp))
            identify?.invoke()
            links.names?.let { NameNoteLines(row.plant, it) }
            CollectorProfileFacts(page.collectorOrigin, links.mentionPage)
            if (page.hasFamily) links.family?.let {
                app.stikling.story.StoryLink(stringResource(R.string.story_family_tree_link), it)
            }
        }
    }
    if (row.status in listOf(PlantStatus.GivenAway, PlantStatus.Sold) && links.edit != null) item(key = "passon-link") {
        LinkButton(stringResource(R.string.pass_on_send), onClick = { doing.open("passon") })
    }
    if (row.plant.inCollection) item(key = "still-flowering") { StillFlowering(growing, Modifier.padding(bottom = 14.dp)) }
    if (checks != null) item(key = "name-check") {
        NameCheckPanel(checks, row.pictures, names.plant(row.plant).text, photos, text,
            canEdit = links.edit != null, open = openCheck, openPhoto = openPhoto, modifier = Modifier.padding(top = 8.dp))
    }
    item(key = "photo") {
        val cover = row.cover
        if (cover != null) Hero(row.pictures, cover, names.plant(row.plant).text, text, photos, openPhoto) else NoPhoto()
    }
    if (bar.canLog) item(key = "add-photo") { addPhoto(Modifier.padding(top = 10.dp).fillMaxWidth()) }
    if (row.active) item(key = "water") {
        Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            WaterLine(page, today, text, Modifier)
            page.wateringSeasons?.let { Text(seasonalWateringText(it, page.form), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
    if (harvest != null) item(key = "harvest") { HarvestLine(harvest, today, text) }
    if (page.notLogged.isNotEmpty()) item(key = "not-logged") {
        NotLoggedPeriodLine(page.notLogged, links.edit != null) { doing.open(it) }
    }
    if (large && !wide && bar.canLog && bar.canCare) item(key = "water-button") {
        WaterButton(bar, page, text, Modifier.padding(top = 16.dp).fillMaxWidth())
    }
    item(key = "move") { MoveCard(doing, Modifier.padding(top = 16.dp)) }
    item(key = "about") {
        // One card, so the diary starts on the first screen of a phone
        Card(Modifier.padding(top = 16.dp)) {
            Status(page, today, text, doing)
            About(page, today, text, names, links, wide, doing)
            PlantSpeciesSection(row.plant, links.names?.open)
        }
    }
    item(key = "report") {
        val report = LocalReportProblem.current
        if (report != null && page.row.plant.inCollection) {
            OutlineButton({ report(page.row.plant.id) }, Modifier.padding(top = 12.dp)) {
                Text(stringResource(R.string.problems_problem_somethings_wrong))
            }
        }
    }
}

@Composable
private fun Name(row: PlantRow, names: SubjectNames, doing: PlantDoing) {
    val name = names.plant(row.plant)
    val style = MaterialTheme.typography.headlineLarge
    Row(verticalAlignment = Alignment.Top) {
        Text(name.text, Modifier.weight(1f).semantics { heading() }, style = if (name.italic) {
            // Bricolage has no italic, so a botanical name is set in the system font
            style.copy(fontFamily = null, fontStyle = FontStyle.Italic, fontWeight = FontWeight.SemiBold, fontSize = 30.sp)
        } else style.copy(fontSize = 36.sp, lineHeight = 40.sp))
        FavouriteStar(doing)
    }
    val under = listOfNotNull(names.botanicalUnderNickname(row.plant))
    for (line in under) Text(line, Modifier.padding(top = 4.dp), fontStyle = FontStyle.Italic,
        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (row.plant.livesElsewhere) {
        val owner = row.livesWith
        Text(if (owner == null) stringResource(R.string.plant_page_not_mine) else stringResource(R.string.plant_page_lives_with, owner),
            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        StandingLines(doing)
        return
    }
    val status = when (row.status) {
        PlantStatus.Died -> R.string.plants_status_died
        PlantStatus.GivenAway -> R.string.plants_status_given_away
        PlantStatus.Sold -> R.string.plants_status_sold
        // The line about the pot says whose it is
        PlantStatus.Active -> if (row.active || doing.standing?.pottedWith != null) null else R.string.plants_status_potted_with_other
        null -> R.string.plants_unknown_status
    }
    if (status != null) Text(stringResource(R.string.plant_page_left, stringResource(status)), Modifier.padding(top = 8.dp),
        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold), color = MaterialTheme.colorScheme.onBackground)
    StandingLines(doing)
}

/** Where the first photo will be. The button for adding one goes in here. */
@Composable
private fun NoPhoto() {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.tertiaryContainer)
        .heightIn(min = 144.dp).padding(16.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(painterResource(R.drawable.ic_propagate), null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.tertiary)
        Text(stringResource(R.string.plant_page_no_photo), Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onTertiaryContainer)
    }
}

/** When it last got water, and what the meter said. It never says to water. */
@Composable
private fun WaterLine(page: PlantPage, today: LocalDate, text: DiaryText, modifier: Modifier) {
    val last = page.lastWatering
    val line = if (last == null) stringResource(when (page.form) {
        WateringForm.TopWatered -> R.string.plant_page_not_watered
        WateringForm.Reservoir -> R.string.plant_page_not_refilled
        WateringForm.InWater -> R.string.plant_page_not_topped_up
    }) else stringResource(when {
        last.kind == CareKind.Watered -> R.string.plant_page_watered
        page.form == WateringForm.Reservoir -> R.string.plant_page_refilled
        else -> R.string.plant_page_topped_up
    }, text.ago(last.day, today))
    val reading = page.lastReading?.let { stringResource(R.string.plant_page_last_reading, it.moisture.toString(), text.ago(it.day, today)) }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(R.drawable.ic_drop), null, Modifier.padding(top = 2.dp).size(iconSize(20)), tint = MaterialTheme.colorScheme.primary)
        // The reading goes on its own line when there isn't room for both
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(line)
            reading?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** What is going on with the plant now, one row for each thing. */
@Composable
private fun Status(page: PlantPage, today: LocalDate, text: DiaryText, doing: PlantDoing) {
    if (!page.row.active) return
    val colors = MaterialTheme.colorScheme
    val between = if (largeText()) "\n" else " · "
    val openProblem = LocalOpenProblem.current
    val rows = buildList<@Composable () -> Unit> {
        val standing = doing.standing
        val raised = standing?.flag
        if (standing != null && raised != null) add { FlagRow(doing, raised, PlantAction.ClearFlag(standing.flagSince, raised.reason)) }
        else page.attention?.let { flag ->
            add { StatusRow(R.drawable.ic_alert, stringResource(R.string.today_needs_attention), flag.reason, colors.onSurface) }
        }
        for (problem in page.problems) add {
            val again = problem.lookAgainOn?.let {
                if (it <= today) stringResource(R.string.plant_page_look_again_today) else stringResource(R.string.plant_page_look_again, text.shortDay(it))
            }
            // A problem is watched and not an alarm, so it isn't red. Red is for pests.
            StatusRow(R.drawable.ic_wilting_leaf, text.problem(problem), listOfNotNull(stringResource(R.string.plant_page_since, text.shortDay(problem.startedOn)), again).joinToString(between), colors.onSurface,
                openProblem?.let { open -> { open(Pages.problem(problem.id)) } })
        }
        for (case in page.pests) add {
            StatusRow(R.drawable.ic_pest, pestName(case.pest, text), since(case.startedOn, text), colors.error,
                openProblem?.let { open -> { open(Pages.case(case.id)) } })
        }
        page.row.plant.quarantinedSince?.let { add { StatusRow(R.drawable.ic_quarantine, stringResource(R.string.plants_quarantine),
            standing?.let { now -> quarantineLine(now, today, text) } ?: since(it, text)) } }
        page.row.plant.dormantSince?.let {
            add { StatusRow(R.drawable.ic_moon, stringResource(R.string.plants_dormant), dormantLine(it, today, text)) }
        }
    }
    for (row in rows) {
        row()
        HorizontalDivider()
    }
}

@Composable
private fun pestName(pest: Pest, text: DiaryText) =
    if (pest == Pest.Other) stringResource(R.string.prop_tl_kind_pest) else text.pest(pest)

@Composable
private fun since(day: LocalDate, text: DiaryText) = stringResource(R.string.plant_page_since, text.fullDate(day))

@Composable
private fun StatusRow(icon: Int, title: String, detail: String?, tint: Color = MaterialTheme.colorScheme.primary, open: (() -> Unit)? = null) {
    val tap = open?.let { Modifier.clickable(role = Role.Button, onClick = it) } ?: Modifier
    Row(Modifier.fillMaxWidth().then(tap).padding(horizontal = 14.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(icon), null, Modifier.size(iconSize(24)), tint = tint)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (!detail.isNullOrBlank()) Meta(detail)
        }
        if (open != null) Icon(painterResource(R.drawable.ic_chevron_right), null, Modifier.align(Alignment.CenterVertically).size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Card(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(content = content)
    }
}

/** The plant's facts, its own notes and its family. Folded on a phone, where the diary comes first, and open on a wide screen. */
@Composable
private fun About(page: PlantPage, today: LocalDate, text: DiaryText, names: SubjectNames, links: PlantLinks, wide: Boolean, doing: PlantDoing) {
    var unfolded by rememberSaveable { mutableStateOf(false) }
    val open = wide || unfolded
    val row = page.row
    val acquired = row.acquired?.let { text.acquired(it) }
    Column {
        val short = listOfNotNull(row.medium?.let(text::medium), acquired, page.propagations.size.takeIf { it > 0 }?.let {
            pluralStringResource(R.plurals.plant_page_propagation_count, it, it.toString())
        }).joinToString(" · ")
        Row(Modifier.fillMaxWidth().then(if (wide) Modifier else Modifier.clickable(role = Role.Button) { unfolded = !unfolded }.semantics {
            if (unfolded) collapse { unfolded = false; true } else expand { unfolded = true; true }
        }).heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.plant_page_about), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                if (!open && short.isNotEmpty()) Meta(short)
            }
            if (!wide) Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(20.dp).rotate(if (unfolded) 180f else 0f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(bottom = 8.dp)) {
                Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (row.active) row.room?.let { room -> links.roomMap?.let { go ->
                        TextButton(onClick = { go(room.id) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.map_show_on_map))
                        }
                    } }
                    row.notes?.let { Text(it, Modifier.padding(bottom = 4.dp)) }
                    row.number?.let { Fact(R.string.plant_page_number, stringResource(R.string.plants_number, it.removePrefix("#"))) }
                    acquired?.let { Fact(R.string.plants_acquired, it) }
                    row.origin?.let { Fact(R.string.plants_origin, text.origin(it)) }
                    row.source?.let { Fact(R.string.plants_source, it) }
                    row.medium?.let { Fact(R.string.plants_medium, text.medium(it)) }
                    if (page.wickInOuterPot) CareGuideLink(CareGuide.Wick, doing.name, row.medium)
                    page.waterType?.let { water ->
                        Fact(R.string.plant_water_detail, stringResource(when (water) {
                            PlantWater.Tap -> R.string.plant_water_gets_tap
                            PlantWater.Demineralised -> R.string.plant_water_gets_demineralised
                            PlantWater.Rain -> R.string.plant_water_gets_rain
                        }))
                    }
                    ProfileStandingLight(page.profileLight)
                    ProfileCareLikes(page.profileCare, row.plant) { label, value -> Fact(label, value) }
                    page.potWeights?.let { ProfilePotWeightLine(it) }
                    page.yieldMoney?.let { PlantYieldLine(it) }
                    remember(page, today) { page.lastTaken(today) }?.let { last ->
                        val ago = text.ago(minOf(today, last.on), today)
                        Text(if (last.inLastYear > 0) stringResource(R.string.plant_page_last_taken_year, ago, last.inLastYear)
                            else stringResource(R.string.plant_page_last_taken, ago))
                    }
                    if (row.plant.quarantinedSince != null) CareGuideLink(CareGuide.CheckingForPests, doing.name)
                    page.lastChecked?.let { day ->
                        Fact(R.string.problems_last_checked, if (day.daysUntil(today) <= 1) text.ago(minOf(day, today), today).replaceFirstChar(Char::uppercase)
                            else "${text.fullDate(day)} · ${text.ago(day, today)}")
                    }
                    doing.standing?.let { movedLine(it, text) }?.let { Fact(R.string.plant_actions_moved, it) }
                    if (row.plant.tags.isNotEmpty()) Fact(R.string.plants_tags, row.plant.tags.joinToString(", "))
                    PlantOwnFieldFacts(page.ownFields)
                }
                if (page.hasFamily) links.family?.let {
                    app.stikling.story.StoryLink(stringResource(R.string.story_see_family_tree), it)
                }
                links.names?.let { DictionaryLink(row.plant, it.open) }
                app.stikling.speciesfacts.SpeciesFactsLink(row.plant.id, row.plant.genus, row.plant.species,
                    row.plant.cultivar, row.plant.nameQualifier?.name)
                Family(page, names, links)
                CollectorRelatives(page.collectorOrigin, names, links.plant)
                links.breeding?.let { open -> app.stikling.crosses.PlantCrossLinks(row.plant.id, open) }
            }
        }
    }
}

@Composable
private fun Fact(label: Int, value: String) {
    if (largeText()) Column(Modifier.semantics(mergeDescendants = true) {}) {
        Meta(stringResource(label))
        Text(value)
    } else Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(label), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), textAlign = TextAlign.End)
    }
}

/** The plants and propagations it is related to. Each one opens. */
@Composable
private fun Family(page: PlantPage, names: SubjectNames, links: PlantLinks) {
    val resources = LocalResources.current
    val words = remember(resources) { PropagationText(resources) }
    @Composable
    fun plant(row: PlantRow, label: Int) = Relative(names.plant(row.plant).text, stringResource(label)) { links.plant(row.plant.id) }
    @Composable
    fun batch(batch: Batch, label: Int?) = Relative(names.propagation(batch.propagation).text,
        label?.let { stringResource(it) } ?: words.summary(batch)) { links.propagation(batch.id) }
    page.parent?.let { plant(it, R.string.plant_page_parent) }
    ProfileGenerationLine(page.generation, links.plant)
    page.cameFrom?.let { batch(it, R.string.plant_page_came_from) }
    page.pottedWith?.let { plant(it, R.string.plant_page_potted_with) }
    if (page.propagations.isNotEmpty()) {
        SmallHeading(stringResource(R.string.plant_page_propagations))
        for (one in page.propagations) batch(one, null)
    }
    if (page.youngPlants.isNotEmpty()) {
        SmallHeading(stringResource(R.string.plant_page_young))
        for (one in page.youngPlants) Relative(names.plant(one.plant).text, one.location) { links.plant(one.plant.id) }
    }
}

@Composable
internal fun SmallHeading(title: String) {
    Text(title, Modifier.padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 6.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun Relative(name: String, detail: String?, divider: Boolean = true, open: () -> Unit) {
    if (divider) HorizontalDivider(Modifier.padding(horizontal = 14.dp))
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open).heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            detail?.let { Meta(it) }
        }
        Icon(painterResource(R.drawable.ic_chevron_right), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DiaryHeading() {
    Text(stringResource(R.string.plant_page_diary), Modifier.padding(top = 22.dp, bottom = 12.dp).semantics { heading() },
        style = MaterialTheme.typography.headlineLarge.copy(fontSize = 26.sp, lineHeight = 30.sp))
}

private class Bar(
    /** Null for someone who can't change the plant. */
    val menu: (() -> Unit)?,
    val canLog: Boolean, val canCare: Boolean, val busy: Boolean, val kind: CareKind, val done: Boolean,
    val note: () -> Unit, val care: () -> Unit, val water: () -> Unit,
)

/** Note, the watering this plant gets, and all other care. The button for a photo goes last, as an icon of its own. */
@Composable
private fun ActionRow(bar: Bar, page: PlantPage, text: DiaryText) {
    val large = largeText()
    Row(Modifier.tourMark(TourStop.Plant), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(bar.note, Modifier.weight(1f).heightIn(min = 52.dp), shape = ControlShape, contentPadding = PaddingValues(8.dp)) {
            Label(R.drawable.ic_note, stringResource(R.string.plant_page_note))
        }
        if (bar.canCare) {
            // With large text three names don't fit beside each other, so this one is under the photo
            if (!large) WaterButton(bar, page, text, Modifier.weight(1.15f))
            Outlined(bar.care, Modifier.weight(1f)) { Label(R.drawable.ic_trowel, stringResource(R.string.plant_page_care)) }
        }
    }
}

/** One tap logs a watering for today. It is a record of what was done, so it says so, as in the round. */
@Composable
private fun WaterButton(bar: Bar, page: PlantPage, text: DiaryText, modifier: Modifier) {
    val kind = text.care(bar.kind, page.form)
    val spoken = stringResource(if (bar.done) R.string.plant_page_logged_already else R.string.plant_page_log_today, kind)
    Outlined(bar.water, modifier.semantics {
        contentDescription = spoken
        toggleableState = ToggleableState(bar.done)
    }, enabled = !bar.done && !bar.busy, picked = bar.done) { Label(if (bar.done) R.drawable.ic_check else R.drawable.ic_drop, kind) }
}

@Composable
private fun Outlined(onClick: () -> Unit, modifier: Modifier, enabled: Boolean = true, picked: Boolean = false, content: @Composable RowScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    OutlinedButton(onClick, modifier.heightIn(min = 52.dp), enabled, ControlShape, contentPadding = PaddingValues(8.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary,
            disabledContainerColor = if (picked) colors.primaryContainer else Color.Transparent,
            disabledContentColor = if (picked) colors.onPrimaryContainer else colors.onSurfaceVariant),
        border = BorderStroke(1.dp, if (enabled) colors.primary else colors.outlineVariant), content = content)
}

@Composable
private fun Label(icon: Int, text: String) {
    Icon(painterResource(icon), null, Modifier.size(iconSize(20)))
    Text(text, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelLarge, maxLines = 2)
}

/** What was just saved, with a way to undo a watering, or why nothing was. */
@Composable
private fun StatusLine(state: PlantPageState, page: PlantPage, visible: Boolean, text: DiaryText, actions: PlantPageActions, modifier: Modifier = Modifier) {
    val saved = state.saved
    val problem = state.problem
    if (!visible || saved == null && problem == null) return
    val kind = text.care(WateringForms.doneKind(page.form), page.form)
    val said = when (saved) {
        is JustSaved.Watering -> saved.withFeed?.let { stringResource(R.string.plant_page_saved_with_feed, kind, it) }
            ?: stringResource(R.string.plant_page_saved_watering, kind)
        JustSaved.Care -> stringResource(R.string.plant_page_saved_care)
        JustSaved.Note -> stringResource(R.string.plant_page_saved_note)
        JustSaved.Measured -> stringResource(R.string.measure_saved)
        JustSaved.Correction -> stringResource(R.string.plant_page_saved_correction)
        JustSaved.Status -> stringResource(R.string.plant_form_gone_saved)
        is JustSaved.Action -> stringResource(if (saved.action.isFirstLeaf()) R.string.plant_actions_step_leaf else R.string.plant_actions_saved)
        JustSaved.Deletion -> stringResource(R.string.plant_page_saved_deletion)
        is JustSaved.NameCheck -> stringResource(if (saved.evidenceLeftOff) R.string.name_check_evidence_left_off else R.string.name_check_saved)
        else -> stringResource(R.string.plant_page_saved_undone)
    }
    val undo: (@Composable () -> Unit)? = if (saved !is JustSaved.Watering) null else {
        { TextButton({ actions.undoWatering(saved.logId) }, enabled = !state.busy) { Text(stringResource(R.string.plant_page_undo)) } }
    }
    SavedLine(problem, said, saved to state.writes, actions::messageSeen, modifier, undo)
}
