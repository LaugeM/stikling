package app.stikling.propagations

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.plantform.PlantFlag
import app.stikling.core.propagations.BatchAction
import app.stikling.core.propagations.BatchEndMenu
import app.stikling.core.propagations.BatchStanding
import app.stikling.growing.LeafMenuRow
import app.stikling.plantform.FoldCard
import app.stikling.plantform.SwitchRow
import app.stikling.plants.*
import app.stikling.rooms.Hint
import kotlinx.datetime.daysUntil

/** The propagation as it stands and what can be done with it, for the menu, its sheets and the marks on the page. */
internal class BatchDoing(
    val state: BatchMenuState, text: DiaryText, val language: String, canEdit: Boolean, val signedIn: Boolean,
    /** The sheet that is open. */
    val sheet: String?,
    saved: MutableState<ActionDraft>, unsaved: MutableState<List<ActionDraft>>, act: (BatchAction) -> Unit, val retry: () -> Unit, val seen: () -> Unit,
    show: (String) -> Unit, sending: (() -> Unit) -> Unit, close: () -> Unit, leave: () -> Unit,
) : PageDoing<BatchAction>(state.today, state.busy, state.problem, state.refusal, text, canEdit, saved, unsaved, act, show, sending, close, leave) {
    val standing = state.standing
    override val marks: StoredMarks = standing?.let { stored ->
        StoredMarks(stored.flag?.let { PlantFlag(it.reason, stored.waitsFor(today)) }, stored.flagSince, stored.verdict,
            stored.data.batch.dormantSince.takeIf { stored.isActive }, stored.data.spare)
    } ?: StoredMarks()

    val offered get() = standing?.data?.spare ?: 0
    /** A finished one has nothing left to do, so its flag isn't shown. */
    val raised get() = flag.takeIf { standing?.isActive == true }
    val hasMarks get() = raised != null || restingSince != null || offered > 0 || verdict.verdict != null
    val isDeleting get() = state.busy || state.saved == BatchAction.Delete
}

/** Null while no propagation is open. [deleted] leaves the page after it was deleted here. */
@Composable
internal fun rememberBatchDoing(app: StiklingApplication, batchId: String?, active: ActiveRecords?, revision: Long, deleted: () -> Unit): BatchDoing? {
    if (batchId == null || active == null) return null
    return key(batchId) {
        // Another person, role or collection gets one of its own, so nothing chosen for one is saved in another
        val model: BatchMenuViewModel = viewModel(key = "batch-menu|$batchId|${active.space.id}|${active.hashCode()}",
            factory = viewModelFactory { initializer { BatchMenuViewModel(app, batchId, active) } })
        rememberBatchDoing(model, active, revision, deleted)
    }
}

@Composable
internal fun rememberBatchDoing(model: BatchMenuViewModel, active: ActiveRecords, revision: Long, deleted: () -> Unit): BatchDoing {
    LifecycleStartEffect(model, revision) {
        model.refresh()
        onStopOrDispose {}
    }
    DisposableEffect(model) { onDispose(model::left) }
    val state by model.state.collectAsStateWithLifecycle()
    val language = stringResource(R.string.today_language)
    val resources = LocalResources.current
    val text = remember(resources, language) { DiaryText(resources, language) }

    val draft = rememberActionDraft()
    val unsaved = rememberUnsaved()
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var sent by rememberSaveable { mutableStateOf<String?>(null) }
    var writes by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(state.writes) {
        // Only the sheet that was sent closes. One that was opened while another tap was being saved stays.
        if (state.writes > writes && sent != null) {
            unsaved.value = unsaved.value.filterNot { it.sheet == sent }
            if (sheet == sent) sheet = null
            sent = null
        }
        writes = state.writes
    }
    LaunchedEffect(state.problem, state.refusal) { if (state.problem != null) sent = null }
    val isDeleted = state.saved == BatchAction.Delete
    val leavePage by rememberUpdatedState(deleted)
    LaunchedEffect(isDeleted) { if (isDeleted) leavePage() }

    return BatchDoing(state, text, language, active.canEdit, active.login != null, sheet, draft, unsaved, model::act, model::refresh, model::messageSeen,
        show = {
            model.messageSeen()
            sheet = it
        },
        sending = { write ->
            sent = sheet
            write()
        },
        close = {
            // What was chosen is dropped, but not while it is being saved, since that can still fail
            if (!state.busy) unsaved.value = unsaved.value.filterNot { it.sheet == sheet }
            sheet = null
            model.messageSeen()
        },
        leave = { sheet = null })
}

@Composable
internal fun BatchMenuButton(doing: BatchDoing) {
    if (doing.canEdit) IconButton({ doing.open("menu") }) {
        Icon(painterResource(R.drawable.ic_dots), stringResource(R.string.batch_end_propagations_det_more_label), tint = MaterialTheme.colorScheme.primary)
    }
}

/** In place of a propagation that isn't in the collection. One that is being deleted here is about to be left, so nothing is said. */
@Composable
internal fun BatchMissing(doing: BatchDoing?) {
    if (doing?.isDeleting != true) Text(stringResource(R.string.prop_det_not_found), Modifier.padding(16.dp))
}

@Composable
internal fun BatchMenuSheets(doing: BatchDoing, files: app.stikling.orders.ProfileFiles? = null, openSwap: (() -> Unit)? = null, printLabel: (String) -> Unit = {}) {
    val which = doing.sheet ?: return
    // Someone who became a helper or a viewer has nothing to do here any more
    if (!doing.canEdit) {
        LaunchedEffect(which) { doing.leave() }
        return
    }
    // After the app was stopped the propagation is read again before its sheet can be shown
    if (which != "menu" && doing.state.reading == BatchReading.Loading) return
    if (which == "menu") MenuSheet(which, R.string.batch_end_propagations_det_more_label, doing) {
        Rows(doing, printLabel)
        if (doing.standing != null) app.stikling.orders.ProfileFileMenu(files, doing.close)
    }
    else ActionSheets(which, doing, openSwap)
}

@Composable
private fun Rows(doing: BatchDoing, printLabel: (String) -> Unit) {
    val standing = doing.standing
    if (standing == null) {
        when (doing.state.reading) {
            BatchReading.Loading -> CircularProgressIndicator(Modifier.padding(20.dp))
            BatchReading.Failed -> Column(Modifier.padding(horizontal = 20.dp)) {
                Hint(stringResource(R.string.prop_error))
                OutlineButton(stringResource(R.string.plants_retry), doing.retry)
            }
            BatchReading.Gone -> Hint(stringResource(R.string.prop_det_not_found), Modifier.padding(horizontal = 20.dp))
            else -> Hint(stringResource(R.string.batch_end_unreadable), Modifier.padding(horizontal = 20.dp))
        }
        return
    }
    // The order is the web's. What the app doesn't have yet is left out.
    for (row in standing.data.menu) when (row) {
        BatchEndMenu.Attention -> MenuRow(R.drawable.ic_flag, stringResource(if (doing.flag == null) R.string.plant_actions_flag else R.string.plant_actions_flag_change),
            doing.flag?.reason ?: stringResource(R.string.plant_actions_flag_hint), true) { doing.openFlag() }
        BatchEndMenu.Verdict -> MenuRow(R.drawable.ic_checklist, stringResource(R.string.plant_actions_verdict),
            verdictLine(doing.verdict) ?: stringResource(R.string.plant_actions_verdict_hint), true) { doing.openVerdict() }
        BatchEndMenu.OfferSpares -> {
            MenuRow(R.drawable.ic_swap, stringResource(R.string.plant_form_swap),
                if (doing.offered > 0) offered(doing.offered) else stringResource(R.string.batch_end_propagations_det_offer_some), true) {
                doing.open("act:spare", ActionDraft(wasCount = doing.offered))
            }
            // Only an account can have a public page, and the phone can't see whether there is one
            if (doing.signedIn && standing.canBePublic) Column(Modifier.padding(horizontal = 20.dp)) {
                SwitchRow(stringResource(R.string.plant_actions_public), !standing.data.hiddenFromPublicPage, stringResource(R.string.plant_actions_public_note)) { on ->
                    if (!doing.busy) doing.act(BatchAction.Hide(!on))
                }
            }
        }
        BatchEndMenu.Leaf -> LeafMenuRow(SubjectType.Propagation, standing.data.batch.id, doing.close)
        BatchEndMenu.Rest -> MenuRow(R.drawable.ic_moon, stringResource(R.string.plants_dormant), stringResource(R.string.batch_end_propagations_det_dormant_hint), true) {
            doing.open("act:dormant")
        }
        BatchEndMenu.Wake -> MenuRow(R.drawable.ic_sun, stringResource(R.string.plant_actions_woken),
            doing.restingSince?.let { stringResource(R.string.plant_actions_dormant_for, doing.text.days(maxOf(0, it.daysUntil(doing.today)))) }, !doing.busy) {
            doing.now(BatchAction.WakeUp)
        }
        BatchEndMenu.PrintLabel -> MenuRow(R.drawable.ic_tag, stringResource(R.string.batch_end_propagations_det_print_label_menu),
            stringResource(R.string.batch_end_propagations_det_print_label_hint), true) {
            doing.close()
            printLabel(standing.data.batch.id)
        }
        BatchEndMenu.Delete -> MenuRow(R.drawable.ic_bin, stringResource(R.string.batch_end_propagations_det_delete), null, true, danger = true) { doing.open("act:delete") }
        else -> {}
    }
}

@Composable
private fun offered(count: Int) = pluralStringResource(R.plurals.batch_end_propagations_det_offered, count, count)

@Composable
private fun ActionSheets(which: String, doing: BatchDoing, openSwap: (() -> Unit)?) {
    val standing = doing.standing
    // It finished or left so that the sheet has nothing to do any more
    val fits = standing != null && (standing.isActive || which == "act:verdict" || which == "act:delete")
    if (standing == null || !fits) {
        LaunchedEffect(which) { doing.leave() }
        return
    }
    doing.CatchUp()
    when (which) {
        "act:flag" -> FlagSheet(doing, listOf(R.string.today_change_water, R.string.plant_actions_flag_look, R.string.batch_end_propagations_attention_reason_pot_up),
            stringResource(R.string.batch_end_propagations_attention_placeholder, stringResource(R.string.today_change_water).lowercase()),
            standing.data.reminder.nextRound, true, { was, now, since -> BatchAction.Flag(was, now, since) })
        "act:verdict" -> VerdictSheet(doing, null) { was, now -> BatchAction.Verdict(was, now) }
        "act:spare" -> SpareSheet(doing, standing, openSwap)
        "act:dormant" -> RestSheet(doing, R.string.batch_end_propagations_det_dormant_help) { since, was -> BatchAction.Rest(since, was) }
        "act:delete" -> DeleteQuestion(doing, BatchAction.Delete, R.string.batch_end_delete_title,
            stringResource(R.string.batch_end_propagations_det_confirm_delete, standing.data.displayName(doing.language)))
        else -> LaunchedEffect(which) { doing.leave() }
    }
}

@Composable
private fun SpareSheet(doing: BatchDoing, standing: BatchStanding, openSwap: (() -> Unit)?) {
    val most = standing.data.batch.remainingCount
    val typed = doing.draft.number ?: doing.offered.toString()
    val count = number(typed, most, least = 0)
    ActionSheet(doing, R.string.plant_form_swap, R.string.plant_form_save, count != null, { BatchAction.Spares(doing.draft.wasCount ?: doing.offered, checkNotNull(count)) }) {
        // It is also refused when fewer are left than were typed, and then nobody touched the number for swap
        if (doing.draft.countChanged) Replaces(doing.draft, offered(doing.offered), count != null && count != doing.offered)
        else if (doing.draft.replaces) FromElsewhere(most, pluralStringResource(R.plurals.batch_end_left_now, most, most))
        NumberBox(doing, stringResource(R.string.batch_end_propagations_edit_spare), typed, most,
            pluralStringResource(R.plurals.batch_end_propagations_det_swap_hint, most, most), least = 0)
        if (openSwap != null) LinkButton(stringResource(R.string.offer_swaptitle), onClick = openSwap)
    }
}

/** What it needs, and what else was marked from the menu. */
@Composable
internal fun BatchMarks(doing: BatchDoing) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        doing.raised?.let { flag -> FoldCard { FlagRow(doing, flag, BatchAction.ClearFlag(doing.flagSince, flag.reason)) } }
        doing.restingSince?.let { Meta(stringResource(R.string.plants_dormant) + " · " + dormantLine(it, doing.today, doing.text)) }
        if (doing.offered > 0) Meta(stringResource(R.string.plant_form_swap) + " · " + offered(doing.offered))
        verdictLine(doing.verdict)?.let { Meta(it) }
    }
}

/** How the last thing from the menu went. An open sheet says it itself. */
@Composable
internal fun BatchStatusLine(doing: BatchDoing) {
    val state = doing.state
    if (doing.sheet != null || state.problem == null && (state.saved == null || state.saved == BatchAction.Delete)) return
    SavedLine(state.problem, stringResource(R.string.plant_actions_saved), state.saved to state.writes, doing.seen, Modifier.padding(horizontal = 16.dp))
}
