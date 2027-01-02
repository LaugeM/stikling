package app.stikling.stocktake

import app.stikling.KeepScreenOn
import app.stikling.LocalMenuLabel
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.annotation.StringRes
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalViewConfiguration
import android.os.SystemClock
import app.stikling.core.storage.RecordStore
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import app.stikling.*
import app.stikling.R
import app.stikling.core.edits.AskFirst
import app.stikling.edits.FormQuestion
import app.stikling.edits.NewerVersion
import app.stikling.edits.SheetCopy
import app.stikling.core.model.StocktakeAnswer
import app.stikling.core.plants.PlantPicture
import app.stikling.core.shelves.*
import app.stikling.core.settings.DateStyle
import app.stikling.plantform.GuardForm
import app.stikling.plantform.draftSaver
import app.stikling.plants.*
import app.stikling.today.SubjectNames
import app.stikling.problems.BackButton
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

private val tapSaver = draftSaver<WalkAnswer>()

@Composable
internal fun StocktakeScreen(view: CollectionView, active: ActiveRecords, openStore: (suspend () -> RecordStore)? = null, back: () -> Unit) =
    StocktakeScreen(view, active, LocalMenuLabel.current, openStore, back)

/** A caller outside More may supply the name of the page the walk will return to. */
@Composable
internal fun StocktakeScreen(
    view: CollectionView, active: ActiveRecords, @StringRes parentTitle: Int,
    openStore: (suspend () -> RecordStore)? = null, back: () -> Unit,
) = RecordsPage(active) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    if (!active.canEdit) {
        Column(Modifier.padding(16.dp)) {
            BackButton(stringResource(parentTitle), back)
            ProblemLine(stringResource(R.string.plant_form_not_allowed))
        }
        return@RecordsPage
    }
    val live by app.sync.state.collectAsState()
    if (live.active != active || view.space != active.space) {
        Column(Modifier.padding(16.dp)) {
            BackButton(stringResource(parentTitle), back)
            Loading()
        }
        return@RecordsPage
    }
    val language = stringResource(R.string.today_language)
    val context = LocalResources.current
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf<StocktakePage?>(null) }
    var session by remember { mutableStateOf<StocktakeSession?>(null) }
    var dateStyle by remember { mutableStateOf(DateStyle.DayFirst) }
    var reload by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    // Saved, so that an answer which must not be sent again still isn't after Android stopped the app.
    var error by rememberSaveable { mutableStateOf<SaveProblem?>(null) }
    var showReviewedResult by rememberSaveable { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val doubleTapMillis = LocalViewConfiguration.current.doubleTapTimeoutMillis
    var lastTap by remember { mutableStateOf<Triple<String, StocktakeAnswer, Long>?>(null) }
    var places by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var part by rememberSaveable { mutableStateOf("rooms") }
    var roomId by rememberSaveable { mutableStateOf<String?>(null) }
    var unchecked by rememberSaveable { mutableStateOf(false) }
    // A plant covers the walk, and its return reads the rows again. Neither that wait nor a
    // different room should move the room index or the walk underneath the plant.
    val roomIndex = rememberLazyListState()
    val walkPosition = key(part, roomId) { rememberLazyListState() }
    val folder = remember(active.space) { SheetCopy.folder(app.noBackupFilesDir, active.person) }
    val departureSaver = remember(folder) {
        Saver<WalkDeparture?, String>(save = { item -> item?.let { d ->
            SheetCopy(folder, d.receipt).saveText("draft", Json.encodeToString(d))?.let { "${d.receipt}|$it" }
        } }, restore = { saved ->
            val copy = SheetCopy(folder, saved.substringBefore('|'))
            copy.readText("draft", saved.substringAfter('|'))?.let { Json.decodeFromString<WalkDeparture>(it) }
        })
    }
    var draft by rememberSaveable(active.space.id, stateSaver = departureSaver) { mutableStateOf<WalkDeparture?>(null) }
    var tap by rememberSaveable(stateSaver = tapSaver) { mutableStateOf<WalkAnswer?>(null) }
    val current = { app.sync.state.value.active == active && active.space == view.space }
    LaunchedEffect(active, language, reload) {
        try {
            if (!current()) return@LaunchedEffect
            failed = false
            val store = openStore?.invoke() ?: app.records.open()
            if (!current()) return@LaunchedEffect
            val connected = StocktakeSession(store, active, Clock.System, TimeZone.currentSystemDefault(), current,
                { app.sync.localWrite(active) })
            val (data, dates) = withContext(Dispatchers.Default) { connected.load(language) to connected.dateStyle() }
            if (current()) { session = connected; dateStyle = dates; page = data }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { if (current()) { failed = true; page = null; session = null } }
    }
    // Personal settings can change while the walk remains open. Refresh just the format,
    // not the walk or a form the person is answering.
    LaunchedEffect(session, view.revision) {
        try {
            val dates = session?.let { connected -> withContext(Dispatchers.Default) { connected.dateStyle() } }
            if (dates != null && current()) dateStyle = dates
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { /* Keep the last successfully read style. */ }
    }
    if (places.isEmpty()) KeepScreenOn()
    fun write(message: String, question: FormQuestion? = null, run: suspend (StocktakeSession) -> Boolean) {
        val connected = session ?: return
        if (busy || !current()) return
        busy = true
        error = null
        showReviewedResult = false
        scope.launch {
            try {
                val announce = withContext(Dispatchers.Default) { run(connected) }
                if (!current()) return@launch
                notice = message.takeIf { announce }
                val finished = draft?.receipt
                draft = null
                finished?.let { token -> scope.launch { SheetCopy(folder, token).clear() } }
                tap = null
                try { page = withContext(Dispatchers.Default) { connected.load(language) } }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { failed = true; page = null; session = null }
            } catch (cancel: CancellationException) { throw cancel }
            catch (ask: AskFirst) { question?.ask(ask.question) }
            catch (review: WalkResultChanged) {
                if (current()) {
                    draft = draft?.copy(reviewed = review.result, reviewedLocation = review.location)
                    showReviewedResult = true
                    error = SaveProblem.Changed
                }
            }
            catch (_: WalkChanged) { error = SaveProblem.Changed }
            catch (_: WalkGone) { error = SaveProblem.PlantGone }
            catch (_: Exception) { error = SaveProblem.Failed }
            finally { busy = false }
        }
    }
    fun answer(action: WalkAnswer, name: String) {
        if (busy || !current()) return
        tap = action
        val message = if (action.clear) R.string.stocktake_announced_cleared else when (action.choice) {
            StocktakeAnswer.Here -> R.string.stocktake_announced_here
            StocktakeAnswer.NotFound -> R.string.stocktake_announced_not_found
            StocktakeAnswer.LabelLost -> R.string.stocktake_announced_label_lost
        }
        write(context.getString(message, name)) { it.answer(action); true }
    }
    // The sheet is only drawn over a loaded page. Until then Back would leave with what was chosen on it.
    var leaveAsked by rememberSaveable { mutableStateOf(false) }
    val hidden = draft?.let { it.form != it.initial } == true && (page == null || session == null)
    LaunchedEffect(hidden) { if (!hidden) leaveAsked = false }
    fun closePart() {
        if (busy) return
        if (hidden) leaveAsked = true
        else if (part != "rooms") {
            part = "rooms"
            unchecked = false
            // An answer that didn't go through keeps the walk locked, so what says why stays with it.
            if (tap == null) error = null
        } else back()
    }
    if (places.isNotEmpty()) {
        OpenPages(app, view, places, R.string.today_stocktake) { next ->
            places = next
            if (next.isEmpty()) { page = null; reload++ }
        }
        return@RecordsPage
    }
    BackHandler(enabled = draft == null || hidden) { closePart() }
    val shown = page
    // A walk or results with nothing left on it draws the room list, so Back has to agree. As on the web,
    // a collection with no plants has no results.
    val emptied = shown != null && when (part) {
        "walk" -> shown.rooms.none { it.id == roomId }
        "results" -> shown.summary.total == 0
        else -> false
    }
    LaunchedEffect(emptied) { if (emptied) { part = "rooms"; unchecked = false } }
    if (shown == null) Column(Modifier.fillMaxSize().padding(16.dp)) {
        BackButton(
            stringResource(if (part == "rooms") parentTitle else R.string.today_stocktake),
            ::closePart,
        )
        if (failed) Retry(R.string.plants_failed) { reload++ } else Loading()
    } else {
        val card = { id: String -> shown.rooms.firstNotNullOfOrNull { it.cards.find { c -> c.raw.key.id == id } } }
        val again = tap
        StocktakeContent(shown, if (emptied) "rooms" else part, roomId, unchecked, busy || again != null, notice,
            // An answer that was still being saved when Android stopped the app comes back without its error.
            (error ?: SaveProblem.Failed.takeIf { again != null && !busy })?.takeIf { draft == null },
            again != null, back = ::closePart,
            retry = {
                if (again != null && (error == null || error == SaveProblem.Failed)) answer(again, card(again.plantId)?.name.orEmpty())
                else { tap = null; error = null; page = null; reload++ }
            },
            nextRoom = { roomId = it; part = "walk"; unchecked = false },
            results = { part = "results" }, filter = { unchecked = it },
            open = { if (!busy) places = listOf(it) },
            answer = { row, value ->
                val now = SystemClock.uptimeMillis()
                val old = lastTap
                if (old == null || old.first != row.raw.key.id || old.second != value || now - old.third > doubleTapMillis) {
                    lastTap = Triple(row.raw.key.id, value, now)
                    answer(WalkAnswer(row, shown.today, value), row.name)
                }
            },
            gone = { row, missing ->
                error = null
                val opened = WalkDeparture.open(row, missing)
                if (opened == null) error = SaveProblem.Refused else draft = opened
            },
            dateStyle = dateStyle, parentTitle = parentTitle,
            listState = if (emptied || part == "rooms") roomIndex else walkPosition,
            picture = { row ->
                LocalPhoto(app.media, active.space, row.coverId?.let { PlantPicture(it, null, null) },
                    row.name, Modifier.size(48.dp), inRow = true)
            })
    }
    draft?.let { d ->
        val question = rememberWalkQuestion(d.receipt, folder)
        val close = {
            if (!busy) {
                // Refused departure sources cannot be used to open the next sheet.
                if (error == SaveProblem.Changed || error == SaveProblem.PlantGone) { page = null; reload++ }
                draft = null
                error = null
                scope.launch { SheetCopy(folder, d.receipt).clear() }
            }
            Unit
        }
        fun save() {
            if (busy) return
            val answers = question.answers
            val attempt = d.submitted(answers)
            draft = attempt
            write(context.getString(R.string.stocktake_announced_gone, d.name), question) { it.depart(attempt, answers) }
        }
        GuardForm(d.receipt, active.space.id, null, d.form != d.initial, false, close, saving = busy)
        if (leaveAsked && hidden) LeaveDialog(stay = { leaveAsked = false }) { leaveAsked = false; close() }
        if (shown != null && session != null) GoneSheet(d.form, busy, error?.takeUnless { it == SaveProblem.Changed && showReviewedResult }, { if (!busy) draft = d.copy(form = it) },
            d.form != d.initial, close, stocktakePlant = d.name,
                openStocktakePlant = { if (!busy) places = listOf("plant:${d.plantId}") }, newer = {
                if (error == SaveProblem.Changed && showReviewedResult && d.reviewed != null) {
                    ProblemLine(stringResource(R.string.stocktake_gone_changed))
                    val result = d.reviewed
                    Muted(listOf(roomLabel(d.reviewedLocation, result.position.roomId),
                        result.mark?.answer?.let { stringResource(answerLabel(it)) } ?: stringResource(R.string.stocktake_unchecked),
                        stringResource(if (result.hasPhoto) R.string.plant_form_photos else R.string.stocktake_no_photo)).joinToString(" · "))
                }
                NewerVersion(question, LeavingWords(context, language == "da"), !busy, ::save, {
                    close()
                    page = null
                    reload++
                })
            }, submit = ::save)
    }
}

@Composable
private fun roomLabel(name: String?, roomId: String?): String =
    name?.takeIf { it.isNotBlank() } ?: stringResource(if (roomId == null) R.string.ci_room_no_room else R.string.ci_room)

private fun answerLabel(a: StocktakeAnswer) = when (a) {
    StocktakeAnswer.Here -> R.string.stocktake_here
    StocktakeAnswer.NotFound -> R.string.stocktake_not_found
    StocktakeAnswer.LabelLost -> R.string.stocktake_label_lost
}

@Composable
private fun Flags(missing: Int, lost: Int, noPhoto: Int = 0) {
    if (missing > 0) Meta(pluralStringResource(R.plurals.stocktake_room_not_found_count, missing, missing))
    if (lost > 0) Meta(pluralStringResource(R.plurals.stocktake_room_label_lost_count, lost, lost))
    if (noPhoto > 0) Meta(pluralStringResource(R.plurals.stocktake_no_photo_count, noPhoto, noPhoto))
}

@Composable
private fun PlantLink(c: StocktakeCard, open: (String) -> Unit, picture: @Composable (StocktakeCard) -> Unit) {
    val names = SubjectNames(LocalResources.current)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        picture(c)
        Column(Modifier.weight(1f)) {
            c.number?.takeIf { it.isNotBlank() }?.let { Meta(it) }
            TextButton(
                { open("plant:" + c.raw.key.id) }, Modifier.heightIn(min = 48.dp),
                shape = RoundedCornerShape(8.dp), contentPadding = PaddingValues(vertical = 6.dp),
            ) {
                Text(c.name, fontStyle = if (names.isBotanical(c.plant)) FontStyle.Italic else null)
            }
            names.botanicalUnderNickname(c.plant)?.let { Text(it, fontStyle = FontStyle.Italic) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StocktakeContent(
    page: StocktakePage, part: String, roomId: String?, unchecked: Boolean, locked: Boolean,
    notice: String?, problem: SaveProblem?, pending: Boolean, back: () -> Unit, retry: () -> Unit,
    nextRoom: (String?) -> Unit, results: () -> Unit, filter: (Boolean) -> Unit, open: (String) -> Unit,
    answer: (StocktakeCard, StocktakeAnswer) -> Unit, gone: (StocktakeCard, Boolean) -> Unit,
    picture: @Composable (StocktakeCard) -> Unit,
    dateStyle: DateStyle = DateStyle.DayFirst, @StringRes parentTitle: Int = LocalMenuLabel.current,
    listState: LazyListState = rememberLazyListState(),
) {
    val room = page.rooms.find { it.id == roomId }?.takeIf { part == "walk" }
    val summary = page.summary
    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        key(part, roomId) {
            LazyColumn(
                Modifier.widthIn(max = 600.dp).fillMaxSize(), state = listState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    BackButton(
                        stringResource(if (part == "rooms") parentTitle else R.string.today_stocktake),
                        back,
                    )
                    notice?.let { Announced { Text(it) } }
                    if (problem != null || pending) {
                        problem?.let { ProblemLine(stringResource(if (it == SaveProblem.Changed) R.string.stocktake_review_changed else it.inForm)) }
                        OutlineButton(stringResource(R.string.plants_retry), retry)
                    }
                }
                if (part == "results") {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Title(stringResource(R.string.stocktake_results_title))
                            // The four counts below are still read individually; don't repeat their total aloud.
                            Muted(stringResource(R.string.stocktake_progress_of, summary.checked, summary.total),
                                Modifier.clearAndSetSemantics { })
                            Panel {
                                for ((res, n) in listOf(R.string.stocktake_here to summary.here,
                                    R.string.stocktake_not_found to summary.notFound.size,
                                    R.string.stocktake_label_lost to summary.labelLost.size, R.string.stocktake_unchecked to summary.unchecked))
                                    Text(stringResource(res) + ": " + n)
                            }
                            if (summary.nothingToFollowUp) Muted(stringResource(R.string.stocktake_results_empty))
                        }
                    }
                    for ((label, rows) in listOf(R.string.stocktake_not_found to summary.notFound,
                        R.string.stocktake_label_lost to summary.labelLost, R.string.stocktake_no_photo to summary.noPhoto)) {
                        if (rows.isEmpty()) continue
                        item { Heading(stringResource(label) + " (" + pluralStringResource(R.plurals.stocktake_room_plants_count, rows.size, rows.size) + ")") }
                        for (result in rows) item {
                            val row = result.card
                            Panel {
                                PlantLink(row, open, picture)
                                Meta(roomLabel(row.location, row.position.roomId))
                                result.markedOn?.let {
                                    Meta(stringResource(R.string.stocktake_marked_on,
                                        stocktakeResultDate(it, dateStyle, stringResource(R.string.today_language))))
                                }
                                if (label == R.string.stocktake_label_lost) OutlineButton(stringResource(R.string.rooms_edit),
                                    { open("edit:" + row.raw.key.id + "|" + Uuid.random()) }, enabled = !locked)
                                OutlineButton(stringResource(R.string.stocktake_mark_as_gone), { gone(row, label == R.string.stocktake_not_found) },
                                    enabled = !locked)
                            }
                        }
                    }
                } else if (room != null) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Title(roomLabel(room.name, room.id))
                            Muted(stringResource(R.string.stocktake_progress_of, room.checked, room.cards.size))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(!unchecked, { filter(false) }, { Text(stringResource(R.string.prop_list_progress_all)) }, Modifier.heightIn(min = 48.dp))
                                FilterChip(unchecked, { filter(true) }, { Text(stringResource(R.string.stocktake_filter_unchecked)) }, Modifier.heightIn(min = 48.dp))
                            }
                        }
                    }
                    val groups = StocktakePageRules.groups(room, unchecked)
                    if (groups.isEmpty()) item { Muted(stringResource(R.string.stocktake_room_all_checked)) }
                    for ((spot, rows) in groups) {
                        if (spot != null) item { Heading(spot) }
                        for (c in rows) item {
                            Panel {
                                PlantLink(c, open, picture)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    for (choice in StocktakePageRules.answers) FilterChip(c.mark?.answer == choice, { answer(c, choice) },
                                        { Text(stringResource(answerLabel(choice))) }, Modifier.heightIn(min = 48.dp), enabled = !locked)
                                }
                            }
                        }
                    }
                    item {
                        val next = page.nextRoom(room.id)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (next != null) {
                                PrimaryButton(stringResource(R.string.stocktake_next_room), true, { nextRoom(next.id) })
                                OutlineButton(stringResource(R.string.stocktake_see_results), results)
                            } else {
                                PrimaryButton(stringResource(R.string.stocktake_see_results), true, results)
                            }
                        }
                    }
                } else {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Title(stringResource(R.string.today_stocktake))
                            if (summary.total == 0) {
                                Muted(stringResource(R.string.stocktake_empty_body))
                                PrimaryButton(stringResource(R.string.stocktake_add_a_plant), true, { open(newPlantPage()) })
                            } else {
                                Muted(stringResource(R.string.stocktake_intro))
                                if (summary.checked > 0) {
                                    Text(stringResource(R.string.stocktake_progress_of, summary.checked, summary.total))
                                    LinearProgressIndicator(progress = { summary.checked.toFloat() / summary.total },
                                        modifier = Modifier.fillMaxWidth().clearAndSetSemantics { })
                                }
                                PrimaryButton(stringResource(R.string.stocktake_see_results), true, results)
                                Flags(summary.notFound.size, summary.labelLost.size, summary.noPhoto.size)
                            }
                        }
                    }
                    for (r in page.rooms) item {
                        // Surface is the clickable container used by the former OutlinedCard.
                        // Keep the entire row a single action; the Panel only draws the row.
                        Surface(onClick = { nextRoom(r.id) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp)) {
                            Panel {
                                Text(roomLabel(r.name, r.id), style = MaterialTheme.typography.titleMedium)
                                Meta(pluralStringResource(R.plurals.stocktake_room_plants_count, r.cards.size, r.cards.size))
                                Text(if (r.done) stringResource(R.string.prop_stage_done)
                                    else stringResource(R.string.stocktake_progress_of, r.checked, r.cards.size))
                                Flags(r.count(StocktakeAnswer.NotFound), r.count(StocktakeAnswer.LabelLost))
                            }
                        }
                    }
                }
            }
        }
    }
}
