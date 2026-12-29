package app.stikling.tidy

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.*
import app.stikling.R
import app.stikling.core.tidy.*
import app.stikling.plantform.GuardForm
import app.stikling.plants.OpenPages
import app.stikling.plants.Retry
import app.stikling.problems.BackButton
import app.stikling.problems.Body
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import app.stikling.rooms.Message
import app.stikling.rooms.SectionLabel
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** Settings > Data > Tidy up. The host supplies the actual Recently removed page for this same collection. */
@Composable
internal fun TidyScreen(
    view: CollectionView,
    onBack: () -> Unit,
    removedPage: @Composable (CollectionView, back: () -> Unit) -> Unit,
) = TidyScreen(view, R.string.settings, onBack, removedPage)

/** A host that opens Tidy up directly from More passes R.string.more as [parentTitle]. */
@Composable
internal fun TidyScreen(
    view: CollectionView,
    @StringRes parentTitle: Int,
    onBack: () -> Unit,
    removedPage: @Composable (CollectionView, back: () -> Unit) -> Unit,
) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val active = sync.active?.takeIf { it.space == view.space }
    if (active == null) { CollectionUnavailable(sync); return }
    if (!active.canEdit) {
        SettingsPage {
            Row { BackButton(stringResource(parentTitle), onBack) }
            Message(stringResource(R.string.tidy_screen_no_access), true)
        }
        return
    }
    RecordsPage(active) {
        val holder = rememberSaveableStateHolder()
        var pages by rememberSaveable(active.space.id) { mutableStateOf(emptyList<String>()) }
        var removed by rememberSaveable(active.space.id) { mutableStateOf(false) }
        BackHandler(enabled = pages.isEmpty() && !removed, onBack = onBack)
        when {
            pages.isNotEmpty() -> OpenPages(app, view, pages, R.string.tidy_up_title) { pages = it }
            removed -> {
                val back = { removed = false }
                BackHandler(onBack = back)
                removedPage(view, back)
            }
            else -> holder.SaveableStateProvider("tidy") {
                val language = stringResource(R.string.today_language)
                var session by remember(active) { mutableStateOf<TidySession?>(null) }
                var data by remember(active) { mutableStateOf<TidySnapshot?>(null) }
                var failed by remember { mutableStateOf(false) }
                var readAgain by remember { mutableIntStateOf(0) }
                LaunchedEffect(active, view.revision, language, readAgain) {
                    try {
                        val store = app.records.open()
                        if (app.sync.state.value.active != active) return@LaunchedEffect
                        val s = TidySession(store, active, Clock.System, TimeZone.currentSystemDefault(),
                            { app.sync.state.value.active == active }, { app.sync.localWrite(active) })
                        val snapshot = withContext(Dispatchers.Default) { s.load(language) }
                        if (app.sync.state.value.active == active) { session = s; data = snapshot; failed = false }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { session = null; data = null; failed = true }
                }
                TidyBody(active.space.id, data, failed, { readAgain++ }, onBack, { removed = true }, { pages = listOf(it) },
                    remove = { choice -> withContext(Dispatchers.Default) { checkNotNull(session).remove(choice, language) } },
                    dismiss = { pair -> withContext(Dispatchers.Default) { checkNotNull(session).dismiss(pair, language) } },
                    parentTitle = parentTitle)
            }
        }
    }
}

/** All confirmed actions are explicit. Recreating the page restores the choice but never runs it. */
@Composable
internal fun TidyBody(
    space: String, data: TidySnapshot?, failed: Boolean, reload: () -> Unit, onBack: () -> Unit,
    openRemoved: () -> Unit, open: (String) -> Unit,
    remove: suspend (TidyChoice) -> TidyOutcome, dismiss: suspend (PairChoice) -> TidyOutcome,
    @StringRes parentTitle: Int = R.string.settings,
) {
    var pending by rememberSaveable(space) { mutableStateOf<String?>(null) }
    var expanded by rememberSaveable(space) { mutableStateOf(arrayListOf<String>()) }
    var message by remember(space) { mutableIntStateOf(0) }
    var first by remember(space) { mutableStateOf("") }
    var second by remember(space) { mutableStateOf("") }
    var busy by remember(space) { mutableStateOf(false) }
    var discard by rememberSaveable(space) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val back = { if (!busy) { if (pending == null) onBack() else discard = true } }
    BackHandler(enabled = busy || pending != null, onBack = back)
    val clear = { pending = null; discard = false }
    GuardForm("tidy-confirm", space, null, pending != null, false, clear, saving = busy)
    if (discard) LeaveDialog(stay = { discard = false }) { discard = false; clear(); onBack() }

    // A confirmation can disappear on a sync, including after a committed action whose
    // acknowledgement was lost when Android stopped. Never silently retarget it.
    LaunchedEffect(data, busy) {
        val p = pending
        if (!busy && data != null && p != null && data.removals.values.none { it.confirmationId == p }) {
            clear()
            message = R.string.tidy_screen_changed
        }
    }
    fun run(label: String, other: String = "", submit: suspend () -> TidyOutcome) {
        if (busy) return
        busy = true
        message = 0
        scope.launch {
            try {
                val result = submit()
                first = label; second = other
                message = when (result) {
                    TidyOutcome.Removed -> R.string.tidy_up_removed
                    TidyOutcome.Kept -> R.string.tidy_screen_no_longer_unused
                    TidyOutcome.Dismissed -> R.string.tidy_up_not_the_same_done
                    TidyOutcome.Changed -> R.string.tidy_screen_changed
                }
                clear()
                reload()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = R.string.round_save_failed }
            finally { busy = false }
        }
    }
    val canOpen = !busy && pending == null
    val report = data?.report
    LazyColumn(Modifier.widthIn(max = 600.dp).fillMaxSize().imePadding(),
        state = rememberKeptListState(space, ready = report != null && !failed),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row {
                val label = stringResource(parentTitle)
                if (busy) InactiveBack(label) else BackButton(label, back)
            }
        }
        item { Title(stringResource(R.string.tidy_up_title)) }
        item {
            Column(Modifier.fillMaxWidth().semantics { isTraversalGroup = true },
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // In the old layout the intro was spoken after the link, its detail and the announcement,
                // and only for a nonempty report. Keep that order even though it is now visually first.
                if (!failed && report != null && !report.isEmpty) {
                    Muted(stringResource(R.string.tidy_up_intro), Modifier.semantics { traversalIndex = 1f })
                } else {
                    Box(Modifier.clearAndSetSemantics { }) { Muted(stringResource(R.string.tidy_up_intro)) }
                }
                PrimaryButton(stringResource(R.string.tidy_up_removed_title), canOpen, openRemoved)
                Muted(pluralStringResource(R.plurals.tidy_up_removed_detail, TidyUpRules.removedWindowDays, TidyUpRules.removedWindowDays))
                Announced {
                    if (message != 0) Text(when (message) {
                        R.string.tidy_up_removed, R.string.tidy_screen_no_longer_unused -> stringResource(message, first)
                        R.string.tidy_up_not_the_same_done -> stringResource(message, first, second)
                        else -> stringResource(message)
                    }, color = if (message == R.string.round_save_failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
        when {
            failed -> item { Retry(R.string.tidy_screen_load_failed, reload) }
            report == null || data == null -> item { Loading() }
            report.isEmpty -> item {
                Panel {
                    Text(stringResource(R.string.tidy_up_nothing), style = MaterialTheme.typography.titleMedium)
                    Muted(stringResource(R.string.tidy_up_nothing_what))
                }
            }
            else -> {
                for (s in TidyUpRules.sections(report)) {
                    val section = s.section
                    val (title, hint) = texts(section)
                    val all = section.name in expanded
                    val count = s.visible(all)
                    item(key = "heading:${section.name}") {
                        Column {
                            SectionLabel("${stringResource(title)} (${s.total})")
                            Muted(stringResource(hint))
                        }
                    }
                    val lines = when (section) {
                        TidySection.NoGenus -> report.noGenus
                        TidySection.NoPhoto -> report.noPhoto
                        TidySection.NoRoom -> report.noRoom
                        TidySection.ParentMissing -> report.parentMissing
                        else -> emptyList()
                    }
                    items(lines.take(count), key = { "${section.name}:${it.id}" }) { row ->
                        val kind = if (section == TidySection.ParentMissing) "propagation" else "plant"
                        NameRow { TidyLink(row.name, { open("$kind:${row.id}") }, enabled = canOpen) }
                    }
                    if (section == TidySection.MaybeSame) {
                        items(report.maybeSame.take(count), key = { "pair:${it.first.id}:${it.second.id}" }) { pair ->
                            Panel {
                                TidyLink(pair.first.name, { open("plant:${pair.first.id}") }, enabled = canOpen)
                                Muted(stringResource(R.string.tidy_up_and))
                                TidyLink(pair.second.name, { open("plant:${pair.second.id}") }, enabled = canOpen)
                                pair.room?.let { Muted(stringResource(R.string.tidy_up_in_room, it)) }
                                val label = stringResource(R.string.tidy_up_not_the_same_for, pair.first.name, pair.second.name)
                                val choice = data.pairs.getValue(pair.first.id to pair.second.id)
                                TidyLink(stringResource(R.string.tidy_up_not_the_same), {
                                    run(pair.first.name, pair.second.name) { dismiss(choice) }
                                }, Modifier.semantics { contentDescription = label }, enabled = canOpen)
                            }
                        }
                    }
                    val removals = when (section) {
                        TidySection.UnusedTags -> report.unusedTags.map { TidyRemoval(TidyRemovalKind.Tag, it) }
                        TidySection.UnusedProducts -> report.unusedProducts.map { TidyRemoval(TidyRemovalKind.Product, it.id) }
                        TidySection.UnusedMixes -> report.unusedMixes.map { TidyRemoval(TidyRemovalKind.Mix, it.id) }
                        else -> emptyList()
                    }
                    items(removals.take(count), key = { "${it.kind}:${it.item}" }) { item ->
                        val choice = data.removals.getValue(item)
                        Panel {
                            Body(choice.label)
                            if (pending != null && pending == choice.confirmationId) {
                                Text(stringResource(R.string.rooms_remove_ask, choice.label))
                                OutlineButton(onClick = { if (pending == choice.confirmationId) run(choice.label) { remove(choice) } },
                                    enabled = !busy, color = MaterialTheme.colorScheme.error) { Text(stringResource(R.string.tidy_up_confirm_yes)) }
                                TidyLink(stringResource(R.string.rooms_cancel), clear, enabled = !busy)
                            } else {
                                val label = stringResource(R.string.act_care_remove, choice.label)
                                TidyLink(stringResource(R.string.rooms_remove), { pending = choice.confirmationId; message = 0 },
                                    Modifier.semantics { contentDescription = label }, enabled = !busy)
                            }
                        }
                    }
                    if (s.canToggle) item(key = "toggle:${section.name}") {
                        val label = if (all) stringResource(R.string.search_show_fewer) else stringResource(R.string.today_show_all, s.total)
                        val toggle = { expanded = ArrayList(if (all) expanded - section.name else expanded + section.name) }
                        TidyLink(label, toggle, Modifier.semantics {
                            if (canOpen) {
                                if (all) collapse { toggle(); true } else expand { toggle(); true }
                            }
                        }, enabled = canOpen)
                    }
                }
            }
        }
    }
}

/**
 * BackButton deliberately has no disabled mode. Do not leave an enabled but ineffective control
 * over a pending write. Its inactive counterpart has the same caption, footprint and decoration.
 */
@Composable
private fun InactiveBack(label: String) {
    TextButton(onClick = {}, modifier = Modifier.offset(x = (-12).dp).heightIn(min = 48.dp), enabled = false,
        contentPadding = ButtonDefaults.TextButtonContentPadding) {
        Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = null, Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text(label)
    }
}

/** A long list of names, so the card is no taller than its button. */
@Composable
private fun NameRow(content: @Composable () -> Unit) {
    val card = RoundedCornerShape(12.dp)
    Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, card)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, card).padding(horizontal = 4.dp, vertical = 2.dp)) { content() }
}

/** Wrapped names need a near-straight edge, including the first digit or letter of each line at 200%. */
@Composable
private fun TidyLink(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean) {
    TextButton(onClick, modifier.heightIn(min = 48.dp), enabled = enabled, shape = RoundedCornerShape(8.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary)) {
        Text(text)
    }
}

private fun texts(section: TidySection) = when (section) {
    TidySection.NoGenus -> R.string.tidy_up_section_no_genus to R.string.tidy_up_hint_open
    TidySection.NoPhoto -> R.string.tidy_up_section_no_photo to R.string.tidy_up_hint_open
    TidySection.NoRoom -> R.string.tidy_up_section_no_room to R.string.tidy_up_hint_open
    TidySection.ParentMissing -> R.string.tidy_up_section_parent_missing to R.string.tidy_up_hint_parent_missing
    TidySection.MaybeSame -> R.string.tidy_up_section_same to R.string.tidy_up_hint_same
    TidySection.UnusedTags -> R.string.tidy_up_section_tags to R.string.tidy_up_hint_tags
    TidySection.UnusedProducts -> R.string.tidy_up_section_products to R.string.tidy_up_hint_products
    TidySection.UnusedMixes -> R.string.tidy_up_section_mixes to R.string.tidy_up_hint_mixes
}
