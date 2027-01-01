package app.stikling.plants

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.core.care.SubjectType
import app.stikling.core.model.PromiseOf
import app.stikling.problems.LocalOpenProblem
import app.stikling.problems.Pages
import app.stikling.growing.FloweringMenuRow
import app.stikling.growing.LeafMenuRow
import app.stikling.promises.PromiseMenuRow
import app.stikling.R
import app.stikling.orders.LocalProfileFiles
import app.stikling.orders.ProfileFileMenu
import app.stikling.core.model.PlantStatus
import app.stikling.core.plantform.PlantAction
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantStanding
import app.stikling.plantform.RadioRow
import app.stikling.plantform.SwitchRow
import app.stikling.rooms.Hint
import kotlinx.datetime.daysUntil

/** How a plant left and that it is back, which have a sheet of their own. Null while the plant can't be marked here. */
internal class PlantLeaving(val gone: (PlantStatus) -> Unit, val back: () -> Unit)

/** The things to do with a plant that aren't needed every day. A part of the menu opens in the same sheet. */
@Composable
internal fun PlantActionsMenu(part: String, doing: PlantDoing, leaving: PlantLeaving?) {
    val standing = doing.standing
    MenuSheet(part, when (part) {
        "menu:sharing" -> R.string.story_share_and_print
        "menu:health" -> R.string.plant_actions_health
        "menu:pot" -> R.string.plant_actions_pot
        "menu:cross" -> R.string.breeding_nav_plant_menu
        "menu:swap" -> R.string.plant_form_swap
        "menu:marks" -> R.string.plant_actions_marks
        "menu:gone" -> R.string.plant_form_gone_menu
        else -> R.string.plant_form_actions
    }, doing, parent = if (part == "menu:swap" && doing.links.breeding != null) "menu:cross" else "menu") {
        when {
            standing == null -> {
                doing.links.propagate?.takeIf { doing.page.row.plant.inCollection }?.let { PropagateRow(doing, it) }
                doing.links.young?.takeIf { doing.page.row.plant.inCollection }?.let { YoungRow(doing, it) }
                Hint(stringResource(R.string.plant_actions_unreadable), Modifier.padding(horizontal = 20.dp))
            }
            !standing.inCollection -> Away(doing, standing, leaving)
            part == "menu:sharing" -> PlantReaderMenuRows(doing)
            part == "menu:health" -> Health(doing, standing)
            part == "menu:pot" -> Pot(doing, standing)
            part == "menu:cross" -> Crossing(doing, standing)
            part == "menu:swap" -> Swap(doing, standing)
            part == "menu:marks" -> Marks(doing, standing)
            part == "menu:gone" -> Leave(doing, leaving)
            else -> Top(doing, standing)
        }
        if (part == "menu" && standing != null && doing.links.edit != null) {
            ProfileFileMenu(LocalProfileFiles.current, doing.close)
        }
        if (part == "menu") {
            // PlantDetail's editor menu has no print action for somebody else's plant.
            // A dead or potted-in plant still gets its print actions here.
            if (standing?.livesElsewhere != true && !doing.page.row.plant.livesElsewhere) {
                if (standing?.inCollection == true) PlantPrintLabelRow(doing) else PlantReaderMenuRows(doing)
            } else Item(R.drawable.ic_note, R.string.publish_share, null) { doing.open("share") }
        }
    }
}

/** These print actions only read. Never show an editor's menu to a helper or viewer. */
@Composable
private fun PlantPrintLabelRow(doing: PlantDoing) {
    doing.links.labels?.let { print ->
        Item(R.drawable.ic_tag, R.string.label_selection_print_label, stringResource(R.string.label_selection_print_label_hint)) {
            doing.close()
            print()
        }
    }
}

@Composable
internal fun PlantReaderMenuRows(doing: PlantDoing) {
    Item(R.drawable.ic_note, R.string.publish_share, null) { doing.open("share") }
    PlantPrintLabelRow(doing)
    Item(R.drawable.ic_note, R.string.plant_describe_menu, stringResource(R.string.plant_describe_menu_hint)) {
        doing.open("describe")
    }
    doing.links.story?.let { story ->
        Item(R.drawable.ic_note, R.string.plant_story_menu_title, stringResource(R.string.plant_story_menu_hint)) {
            doing.close()
            story()
        }
    }
}

/** The sheet of a menu. [part] is "menu", or a part of it with a way back to the rest. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MenuSheet(part: String, title: Int, doing: PageDoing<*>, parent: String = "menu", rows: @Composable () -> Unit) {
    ModalBottomSheet(doing.close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface) {
        // Each part starts at its top
        key(part) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                Text(stringResource(title), Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                doing.problem?.let { ProblemLine(stringResource(it.inMenu), Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
                if (part != "menu") MenuRow(R.drawable.ic_chevron_left, stringResource(R.string.plant_actions_back), null, true) { doing.open(parent) }
                rows()
            }
        }
    }
}

/** What went wrong with something that was tapped, where nothing was typed. */
internal val SaveProblem.inMenu get() = if (this == SaveProblem.Failed) R.string.plant_page_problem_failed_tap else inForm

@Composable
private fun Top(doing: PlantDoing, standing: PlantStanding) {
    doing.links.propagate?.let { PropagateRow(doing, it) }
    if (doing.links.story != null) {
        Item(R.drawable.ic_note, R.string.story_share_and_print, stringResource(R.string.story_share_print_hint), more = true) {
            doing.open("menu:sharing")
        }
    }
    Item(R.drawable.ic_place, R.string.plant_actions_move, doing.page.row.location ?: stringResource(R.string.plant_actions_move_hint)) { doing.open("act:move") }
    Item(R.drawable.ic_flag, R.string.plant_actions_health, stringResource(R.string.plant_actions_health_hint), more = true) { doing.open("menu:health") }
    FloweringMenuRow(doing.page.row.plant.id, doing.close)
    LeafMenuRow(SubjectType.Plant, doing.page.row.plant.id, doing.close)
    val resting = standing.dormantSince
    if (resting == null) Item(R.drawable.ic_moon, R.string.plants_dormant, stringResource(R.string.plant_actions_dormant_hint)) { doing.open("act:dormant") }
    else Item(R.drawable.ic_sun, R.string.plant_actions_woken,
        stringResource(R.string.plant_actions_dormant_for, doing.text.days(maxOf(0, resting.daysUntil(doing.today)))), !doing.busy) { doing.now(PlantAction.WakeUp) }
    Item(R.drawable.ic_pot, R.string.plant_actions_pot, stringResource(R.string.plant_actions_pot_hint), more = true) { doing.open("menu:pot") }
    if (doing.links.breeding != null) Item(R.drawable.ic_swap, R.string.breeding_nav_plant_menu,
        stringResource(R.string.breeding_nav_plant_hint), more = true) { doing.open("menu:cross") }
    else Item(R.drawable.ic_swap, R.string.plant_form_swap, standing.spare?.let { spareName(it) } ?: stringResource(R.string.plant_actions_swap_hint), more = true) { doing.open("menu:swap") }
    Item(R.drawable.ic_tag, R.string.plant_actions_marks, stringResource(R.string.plant_actions_marks_hint), more = true) { doing.open("menu:marks") }
    Item(R.drawable.ic_parcel, R.string.plant_form_gone_menu, stringResource(R.string.plant_actions_gone_hint), more = true) { doing.open("menu:gone") }

}

@Composable
private fun Health(doing: PlantDoing, standing: PlantStanding) {
    Item(R.drawable.ic_flag, if (standing.flag == null) R.string.plant_actions_flag else R.string.plant_actions_flag_change,
        standing.flag?.reason ?: stringResource(R.string.plant_actions_flag_hint)) { doing.openFlag() }
    if (standing.asksVerdict) Item(R.drawable.ic_checklist, R.string.plant_actions_verdict,
        verdictLine(standing.verdict) ?: stringResource(R.string.plant_actions_verdict_hint)) { doing.openVerdict() }
    LocalOpenProblem.current?.let { open ->
        Item(R.drawable.ic_pest, R.string.problems_check_title, stringResource(R.string.problems_check_menu_hint)) {
            doing.close()
            open(Pages.checkPlant(doing.page.row.plant.id))
        }
    }
    val day = standing.quarantineDay(doing.today)
    if (day == null) Item(R.drawable.ic_quarantine, R.string.plants_quarantine, stringResource(R.string.plant_actions_quarantine_hint)) { doing.open("act:quarantine") }
    else Item(R.drawable.ic_check, R.string.plant_actions_quarantine_end, stringResource(R.string.plant_actions_quarantine_for, doing.text.days(day)), !doing.busy) {
        doing.now(PlantAction.EndQuarantine)
    }
}

@Composable
private fun Pot(doing: PlantDoing, standing: PlantStanding) {
    if (!standing.isMoving) Item(R.drawable.ic_drop, R.string.plant_actions_start_move, stringResource(R.string.plant_actions_start_move_hint)) {
        // The one it stands in already, when that is one of the two
        doing.open("act:semihydro", ActionDraft(pick = standing.medium.name.takeIf { it in semiHydro } ?: semiHydro.first()))
    }
    Item(R.drawable.ic_pot, R.string.plant_actions_together, stringResource(R.string.plant_actions_together_hint)) { doing.open("act:together") }
    if (standing.count > 1) {
        Item(R.drawable.ic_wilting_leaf, R.string.plant_actions_some_died, null) { doing.open("act:died", ActionDraft(wasCount = standing.count)) }
        Item(R.drawable.ic_parcel, R.string.plant_actions_some_given, null) { doing.open("act:gave", ActionDraft(wasCount = standing.count)) }
        Item(R.drawable.ic_plants, R.string.plant_actions_some_split, null) { doing.open("act:split", ActionDraft(wasCount = standing.count)) }
    }
    doing.links.copyPlant?.let { copy ->
        Item(R.drawable.ic_sprout, R.string.more_like_plant, stringResource(R.string.more_like_plant_hint)) { doing.close(); copy() }
    }
    doing.links.young?.let { YoungRow(doing, it) }
}

@Composable
private fun PropagateRow(doing: PlantDoing, propagate: () -> Unit) =
    Item(R.drawable.ic_propagate, R.string.batch_form_start, stringResource(R.string.batch_form_start_hint)) { doing.close(); propagate() }

@Composable
private fun YoungRow(doing: PlantDoing, young: () -> Unit) =
    Item(R.drawable.ic_sprout, R.string.plant_form_young, stringResource(R.string.plant_form_young_hint)) { doing.close(); young() }

@Composable
private fun Crossing(doing: PlantDoing, standing: PlantStanding) {
    Item(R.drawable.ic_swap, R.string.plant_form_swap, standing.spare?.let { spareName(it) } ?: stringResource(R.string.plant_actions_swap_hint),
        more = true) { doing.open("menu:swap") }
    val open = doing.links.breeding ?: return
    val id = doing.page.row.plant.id
    fun enter(path: String) { doing.close(); open(path) }
    Item(R.drawable.ic_sprout, R.string.breeding_nav_pod, stringResource(R.string.breeding_nav_pod_hint)) { enter("crosses/new?pod=$id") }
    Item(R.drawable.ic_sprout, R.string.breeding_nav_collect, stringResource(R.string.breeding_nav_collect_hint)) { enter("pollen/new?plant=$id") }
    Item(R.drawable.ic_sprout, R.string.breeding_nav_donor, stringResource(R.string.breeding_nav_donor_hint)) { enter("crosses/new?pollen=$id") }
}

@Composable
private fun Swap(doing: PlantDoing, standing: PlantStanding) {
    // A tap saves it, as on the web
    Column(Modifier.padding(horizontal = 20.dp)) {
        for (mark in listOf(null) + PlantFormDraft.spares) RadioRow(if (mark == null) stringResource(R.string.plant_form_swap_none) else spareName(mark), standing.spare == mark, null) {
            if (standing.spare != mark && !doing.busy) doing.now(PlantAction.Spare(mark)) else if (standing.spare == mark) doing.close()
        }
        Hint(stringResource(R.string.plant_actions_swap_note))
    }
    // The way to promise the plant to someone, as on the web's swap sheet
    PromiseMenuRow(PromiseOf.Plant, doing.page.row.plant.id, closeMenu = { doing.close() })
}

@Composable
private fun Marks(doing: PlantDoing, standing: PlantStanding) {
    LoadOffers(doing)
    Item(R.drawable.ic_tag, R.string.plant_form_tags, standing.tags.joinToString(", ").ifEmpty { null }) { doing.open("act:tags") }
    Item(R.drawable.ic_hand, R.string.plant_form_hand, standing.hands.joinToString(", ").ifEmpty { null }) { doing.open("act:hands") }
    doing.offers?.carriedNote?.let { note ->
        MenuRow(R.drawable.ic_note, stringResource(R.string.plant_actions_add_note, note), stringResource(R.string.plant_actions_add_note_hint), !doing.busy) {
            doing.now(PlantAction.NameNote(note))
        }
    }
    // Only an account can have a public page, and the phone can't see whether there is one
    if (doing.state.signedIn) Column(Modifier.padding(horizontal = 20.dp)) {
        SwitchRow(stringResource(R.string.plant_actions_public), !standing.hidden, stringResource(R.string.plant_actions_public_note)) { on ->
            if (!doing.busy) doing.act(PlantAction.Hide(!on))
        }
    }
}

@Composable
private fun Leave(doing: PlantDoing, leaving: PlantLeaving?) {
    if (leaving != null) {
        Item(R.drawable.ic_parcel, R.string.plant_form_gone_given, stringResource(R.string.plant_form_gone_given_hint), !doing.busy) { leaving.gone(PlantStatus.GivenAway) }
        Item(R.drawable.ic_wilting_leaf, R.string.plant_form_gone_died, stringResource(R.string.plant_form_gone_died_hint), !doing.busy) { leaving.gone(PlantStatus.Died) }
    }
    DeleteRow(doing)
}

/** A plant that left, stands in another one's pot or lives with somebody else has little to do. */
@Composable
private fun Away(doing: PlantDoing, standing: PlantStanding, leaving: PlantLeaving?) {
    if (standing.isGone) leaving?.let {
        Item(R.drawable.ic_edit, R.string.plant_form_gone_change, null, !doing.busy) { it.gone(standing.status) }
        Item(R.drawable.ic_plants, R.string.plant_form_gone_back, stringResource(R.string.plant_form_gone_back_hint), !doing.busy, open = it.back)
    } else if (standing.pottedWith != null) Item(R.drawable.ic_pot, R.string.plant_actions_take_out, stringResource(R.string.plant_actions_take_out_hint)) { doing.open("act:takeout") }
    DeleteRow(doing)
}

@Composable
private fun DeleteRow(doing: PlantDoing) = MenuRow(R.drawable.ic_bin, stringResource(R.string.plant_actions_delete), null, true, danger = true) { doing.open("act:delete") }

@Composable
private fun Item(icon: Int, title: Int, note: String?, enabled: Boolean = true, more: Boolean = false, open: () -> Unit) =
    MenuRow(icon, stringResource(title), note, enabled, more, open = open)

@Composable
internal fun MenuRow(icon: Int, title: String, note: String?, enabled: Boolean, more: Boolean = false, danger: Boolean = false, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(enabled, role = Role.Button, onClick = open).heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(painterResource(icon), null, Modifier.size(24.dp), tint = if (danger) colors.error else colors.primary)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = if (danger) colors.error else colors.onSurface)
            if (note != null) Meta(note)
        }
        if (more) Icon(painterResource(R.drawable.ic_chevron_right), null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
    }
}
