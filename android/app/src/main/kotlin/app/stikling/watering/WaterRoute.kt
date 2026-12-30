package app.stikling.watering

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.*
import app.stikling.R
import app.stikling.core.settings.WaterCheck
import app.stikling.core.today.WaterPassChoice
import app.stikling.core.watering.WaterBook
import app.stikling.core.watering.WaterCard
import app.stikling.core.watering.WaterStage
import app.stikling.core.watering.WaterTap
import app.stikling.core.watering.WaterVisit
import app.stikling.problems.*
import app.stikling.round.RoundRequest
import app.stikling.today.OnTimePassing
import app.stikling.today.SubjectNames
import kotlin.coroutines.cancellation.CancellationException
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

internal fun waterPage(fromToday: Boolean = false) = "water:" + (if (fromToday) "start/" else "rooms/") + Uuid.random()

/** Today keeps its existing one-at-a-time path; the list is a normal page on the caller's stack. */
internal val LocalWaterStart = compositionLocalOf<(() -> Unit)?> { null }
internal val LocalWaterPlants = compositionLocalOf<(() -> Unit)?> { null }
internal val LocalCardRound = compositionLocalOf<((RoundRequest) -> Unit)?> { null }

@Composable
internal fun WaterRoute(app: StiklingApplication, view: CollectionView, page: String, backLabel: Int, back: () -> Unit, open: (String) -> Unit) {
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val owner = sync.active
    if (owner == null || owner.space != view.space) { Loading(); return }
    if (!owner.canLog) { LaunchedEffect(owner) { back() }; return }
    RecordsPage(owner) { key(owner.space.id, page) { WaterPage(app, owner, view.revision, page, backLabel, back, open) } }
}

@Composable
private fun WaterPage(
    app: StiklingApplication, owner: ActiveRecords, revision: Long, page: String, backLabel: Int,
    back: () -> Unit, open: (String) -> Unit,
) {
    KeepScreenOn()
    val lang = stringResource(R.string.today_language)
    val prefs = remember(app) { app.getSharedPreferences("water-pass", Context.MODE_PRIVATE) }
    val space = owner.space.id
    val pref = "$space|${owner.role?.name}|${page.substringBefore('/')}"
    val names = remember(lang) { SubjectNames(app.resources) }
    val scope = rememberCoroutineScope()
    val lock = remember(owner, page) { Mutex() }
    var records by remember(owner, lang) { mutableStateOf<WaterRecords?>(null) }
    var book by remember(owner, lang) { mutableStateOf<WaterBook?>(null) }
    var shownRevision by remember(owner, lang) { mutableLongStateOf(-1) }
    var visit by remember(owner, page) { mutableStateOf<WaterVisit?>(null) }
    var busy by remember(owner) { mutableStateOf(false) }
    var issue by remember(owner) { mutableIntStateOf(0) }
    var notice by remember(owner) { mutableStateOf("") }
    var focus by remember(owner) { mutableStateOf<String?>(null) }
    var retry by remember(owner) { mutableIntStateOf(0) }
    // A cold start can follow a rotated activity, a stopped process or even a force-stop. Never store entire records.
    fun keep(next: WaterVisit) {
        if (app.sync.state.value.active != owner) return
        visit = next
        prefs.edit().putString(pref, Json.encodeToString(next)).apply()
    }
    fun show(fresh: WaterBook) {
        val earlier = visit ?: prefs.getString(pref, null)?.let {
            try { Json.decodeFromString<WaterVisit>(it) } catch (_: IllegalArgumentException) { null }
        } ?: WaterVisit("", "", WaterStage.Rooms)
        val current = earlier.forPage(fresh.day, page, fresh.rooms)
        if (current != visit) keep(current)
        book = fresh
    }
    LaunchedEffect(owner, lang, revision, retry) {
        lock.withLock {
            if (shownRevision == revision && book != null && records?.day() == book?.day) return@withLock
            try {
                val reader = records ?: WaterRecords(app.records.open(), owner, app.readRecords, lang,
                    { app.sync.state.value.active == owner }, { app.sync.localWrite(owner) }, { app.sync.recheckSettings(owner) }).also { records = it }
                show(withContext(Dispatchers.IO) { reader.read() })
                shownRevision = revision
                if (issue == R.string.problems_app_read_failed) issue = 0
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { book = null; issue = R.string.problems_app_read_failed }
        }
    }
    OnTimePassing(owner, checkOnStart = true) { if (book?.day != records?.day()) retry++ }
    val shown = book
    val picked = visit
    val reader = records
    if (shown == null || picked == null || reader == null) {
        Column(Modifier.padding(16.dp)) {
            BackButton(stringResource(backLabel), back)
            if (issue == 0) Loading() else {
                ErrorLine(stringResource(issue))
                SecondaryButton(stringResource(R.string.wp_retry), true, { issue = 0; retry++ })
            }
        }
        return
    }
    // As on the web, the feeds and answers by touch belong to this visit. Going to a plant and back is still the same one.
    var opening by remember(owner, page) { mutableStateOf(false) }
    val leave = {
        // A quick Back can come here before the plant is drawn. It closes the plant, not this list.
        if (opening) opening = false else keep(picked.copy(choices = WaterPassChoice()))
        back()
    }
    BackHandler(onBack = leave)
    val oldRound = LocalCardRound.current
    fun choose(check: WaterCheck) {
        if (busy) return
        busy = true
        // Changing method remains usable without the first settings pull as well.
        keep(picked.copy(localCheck = check.name))
        scope.launch {
            try {
                lock.withLock {
                    withContext(Dispatchers.IO) { reader.chooseCheck(check) }
                    val fresh = withContext(Dispatchers.IO) { reader.read() }
                    keep(checkNotNull(visit).copy(localCheck = null)); show(fresh); issue = 0
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { issue = R.string.wp_check_local }
            finally { busy = false }
        }
    }
    val drawnAt = shownRevision
    fun act(card: WaterCard, tap: WaterTap) {
        if (busy) return
        busy = true
        issue = 0
        scope.launch {
            try {
                lock.withLock {
                    val (written, ok) = withContext(Dispatchers.IO) { reader.tap(shown, card, picked, tap) }
                    if (ok) {
                        val v = checkNotNull(visit)
                        if (tap == WaterTap.Dry || tap == WaterTap.Damp) keep(v.touched(card, tap == WaterTap.Dry, owner.canEdit))
                        val name = card.name(names)
                        notice = when (tap) {
                            WaterTap.Dry -> app.getString(R.string.wp_water_dry_announce, name)
                            WaterTap.Damp -> app.getString(R.string.wp_water_damp_announce, name)
                            WaterTap.Water -> app.getString(R.string.wp_water_watered_announce, name, app.getString(doneLabel(card)).lowercase())
                            WaterTap.Undo -> app.getString(R.string.wp_water_undone, name)
                            is WaterTap.Reading -> app.getString(R.string.wp_water_reads, name, tap.value.toString())
                        }
                        if (tap == WaterTap.Water || tap == WaterTap.Undo) focus = if (tap == WaterTap.Water) "next:${card.key}" else card.key
                    } else issue = R.string.wp_changed_card
                    // A failed refresh must not offer the already committed action a second time.
                    try {
                        val revisionNow = app.collectionView.value.revision
                        val onlyThisTap = ok && revisionNow == drawnAt + (if (written.isEmpty()) 0 else 1)
                        show(withContext(Dispatchers.IO) { if (onlyThisTap) reader.after(shown, written) else reader.read() })
                        shownRevision = revisionNow
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { book = null; issue = R.string.problems_app_read_failed }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { issue = R.string.wp_water_save_failed }
            finally { busy = false }
        }
    }
    WaterScreen(shown, picked, owner.canEdit, names, reader::mayEdit, busy, issue, notice, focus,
        onFocus = { focus = null }, change = { if (!busy) { issue = 0; keep(it) } }, method = ::choose, tap = ::act,
        backLabel = stringResource(backLabel), back = leave, open = { opening = true; open(it) },
        one = oldRound?.let { go -> { req -> back(); go(req) } })
}
