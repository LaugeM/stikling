package app.stikling.plants

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.guides.CareGuide
import app.stikling.guides.CareGuideLink
import app.stikling.guides.TrackedPlant
import app.stikling.core.model.PlantStatus
import app.stikling.core.plantform.*
import app.stikling.largeText
import app.stikling.rooms.LinkButton
import java.time.format.DateTimeFormatter
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toJavaLocalDate

/** The star beside the name. A filled one is a favourite, and only a favourite's star is clay. */
@Composable
internal fun FavouriteStar(doing: PlantDoing) {
    val standing = doing.standing ?: return
    if (!doing.canEdit) return
    val name = stringResource(R.string.plant_actions_favourite)
    val action = stringResource(if (standing.favourite) R.string.plant_actions_favourite_remove else R.string.plant_actions_favourite_mark)
    IconToggleButton(standing.favourite, { doing.now(PlantAction.Favourite(it)) }, Modifier.semantics { onClick(action, null) }, enabled = !doing.busy) {
        Icon(painterResource(if (standing.favourite) R.drawable.ic_star_filled else R.drawable.ic_star), name,
            tint = if (standing.favourite) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** What the page says about the plant under its name, a line for each. Nothing for a plant with nothing to say. */
@Composable
internal fun StandingLines(doing: PlantDoing) {
    val standing = doing.standing ?: return
    @Composable
    fun line(text: String) = Text(text, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

    if (standing.status == PlantStatus.Active && standing.pottedWith != null) {
        val with = doing.page.pottedWith
        val since = standing.pottedSince?.let { doing.text.fullDate(it) }
        val name = with?.let { doing.names.plant(it.plant).text }
        val text = when {
            name == null -> stringResource(R.string.plant_actions_potted_with_deleted)
            since == null -> stringResource(R.string.plant_actions_potted_with, name)
            else -> stringResource(R.string.plant_actions_potted_with_since, name, since)
        }
        if (with == null) line(text) else PlantLine(text) { doing.links.plant(with.plant.id) }
    }
    if (standing.count > 1) line(stringResource(R.string.plant_actions_in_pot, standing.count.toString()))
    if (standing.pottedHere.isNotEmpty()) {
        line(stringResource(R.string.plant_actions_also_in_pot))
        for (other in standing.pottedHere) PlantLine(doing.names.plant(other).text) { doing.links.plant(other.id) }
    }
    if (standing.inCollection) standing.spare?.let { line(spareName(it)) }
    if (standing.hands.isNotEmpty()) line(stringResource(R.string.plant_actions_hand_line, standing.hands.joinToString(", ")))
    verdictLine(standing.verdict)?.let { line(it) }
}

/** Another plant's name that opens its page. */
@Composable
private fun PlantLine(text: String, open: () -> Unit) {
    Row(Modifier.clickable(role = Role.Button, onClick = open).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.secondary)
        Icon(painterResource(R.drawable.ic_chevron_right), null, Modifier.size(iconSize(18)), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun spareName(mark: String): String = when (mark) {
    "CuttingsToSpare" -> stringResource(R.string.plant_form_swap_cuttings)
    "UpForSwap" -> stringResource(R.string.plant_form_swap_plant)
    else -> mark
}

/** "Kept · 4 of 5 · dark new leaves": `Verdicts.Summary`. Null with no answer. */
@Composable
internal fun verdictLine(verdict: PlantVerdict): String? {
    val word = when (verdict.verdict) {
        "Keep" -> R.string.plant_actions_kept
        "Pass" -> R.string.plant_actions_passed
        "Undecided" -> R.string.plant_actions_undecided
        else -> return null
    }
    return listOfNotNull(stringResource(word), verdict.rating?.let { stringResource(R.string.plant_actions_rating, it.toString()) },
        verdict.reason?.trim()?.ifEmpty { null }).joinToString(" · ")
}

/** How long it has been in quarantine and how long it is meant to be. */
@Composable
internal fun quarantineLine(standing: PlantStanding, today: LocalDate, text: DiaryText): String? {
    val since = standing.quarantinedSince ?: return null
    val day = standing.quarantineDay(today).toString()
    val days = (standing.quarantineDays ?: 14).toString()
    return if (since == today) stringResource(R.string.plant_actions_quarantine_since_today, day, days)
        else stringResource(R.string.plant_actions_quarantine_since, text.fullDate(since), day, days)
}

@Composable
internal fun dormantLine(since: LocalDate, today: LocalDate, text: DiaryText): String =
    if (since == today) stringResource(R.string.plant_actions_since_today)
    else stringResource(R.string.plant_page_since, text.fullDate(since)) + (if (largeText()) "\n" else " · ") + text.days(maxOf(0, since.daysUntil(today)))

/** A month or a day a flag waits for, as it is written after "from". */
@Composable
internal fun flagStart(from: String, today: LocalDate, text: DiaryText): String {
    val locale = LocalResources.current.configuration.locales[0]
    val day = LocalDate.parse((from + "-01-01").take(10))
    return if (from.length == 10) text.date(day, today)
        else DateTimeFormatter.ofPattern(stringResource(if (day.year == today.year) R.string.plant_actions_format_month else R.string.plant_actions_format_month_year), locale)
            .format(day.toJavaLocalDate())
}

/** What it needs, with the way to change it or to say it is done with [done]. One that waits is muted. */
@Composable
internal fun <A> FlagRow(doing: PageDoing<A>, flag: PlantFlag, done: A) {
    val colors = MaterialTheme.colorScheme
    val waits = doing.flagWaits
    val since = doing.flagSince?.let {
        when (val days = maxOf(0, it.daysUntil(doing.today))) {
            0 -> stringResource(R.string.plant_actions_ago_today)
            1 -> stringResource(R.string.plant_actions_ago_yesterday)
            else -> stringResource(R.string.plant_page_days_ago, days.toString())
        }
    }
    val time = if (waits != null) stringResource(R.string.plant_actions_flag_from, flagStart(waits, doing.today, doing.text))
        else since?.let { stringResource(R.string.plant_actions_flagged, it) }
    Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = if (doing.canEdit) 4.dp else 12.dp)) {
        Row(Modifier.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(R.drawable.ic_flag), null, Modifier.size(iconSize(24)), tint = if (waits != null) colors.onSurfaceVariant else colors.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.today_needs_attention), style = MaterialTheme.typography.titleMedium,
                    color = if (waits != null) colors.onSurfaceVariant else colors.onSurface)
                Text(flag.reason, color = if (waits != null) colors.onSurfaceVariant else colors.onSurface)
                if (time != null) Meta(time)
            }
        }
        if (doing.canEdit) FlowRow(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LinkButton(stringResource(R.string.plant_actions_change), doing::openFlag, enabled = !doing.busy)
            val clear = { doing.now(done) }
            if (waits != null) LinkButton(stringResource(R.string.plant_actions_remove), clear, enabled = !doing.busy)
            else OutlineButton(stringResource(R.string.plant_actions_done), clear, enabled = !doing.busy)
        }
    }
}

internal val MoveStep.label get() = when (this) {
    MoveStep.RootsWashed -> R.string.plant_actions_step_washed
    MoveStep.FirstWaterRoot -> R.string.plant_actions_step_root
    MoveStep.FirstNewLeaf -> R.string.plant_actions_step_leaf
}

/** The list to tick on the way to semi-hydro. It stays a week after the plant settled, so a wrong tick can be undone. */
@Composable
internal fun MoveCard(doing: PlantDoing, modifier: Modifier = Modifier) {
    val standing = doing.standing ?: return
    val move = standing.move ?: return
    if (!standing.inCollection || !move.showsCard(doing.today)) return
    val today = doing.today
    val text = doing.text
    val medium = move.to?.let(text::medium) ?: stringResource(R.string.plant_actions_semihydro)
    val settledOn = move.settledOn
    var asking by rememberSaveable(move.since.toString()) { mutableStateOf(false) }
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 8.dp)) {
            Text(stringResource(if (settledOn != null) R.string.plant_actions_move_settled else R.string.plant_actions_move_going, medium),
                Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            val weeks = move.weeksToSettle
            Meta(if (settledOn != null && weeks != null) pluralStringResource(R.plurals.plant_actions_move_after, weeks, weeks.toString()) + " · " + text.fullDate(settledOn)
                else stringResource(R.string.plant_actions_move_week, text.shortDay(move.since), move.week(today).toString()))
            for (step in MoveStep.entries) Step(doing, move, step)
            // The card under the guide says how it is going, so the guide only names it
            CareGuideLink(CareGuide.SemiHydro, doing.name, doing.page.row.medium,
                TrackedPlant(doing.name, since = move.since, settled = settledOn != null, page = {}))
            if (settledOn == null && doing.canEdit) {
                if (!asking) LinkButton(stringResource(R.string.plant_actions_stop), { asking = true }, Modifier.offset(x = (-12).dp), enabled = !doing.busy)
                else {
                    Text(stringResource(R.string.plant_actions_stop_ask), Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlineButton(stringResource(R.string.plant_actions_stop), { doing.now(PlantAction.StopMove(move.since)) }, enabled = !doing.busy)
                        LinkButton(stringResource(R.string.plant_actions_cancel), { asking = false })
                    }
                }
            }
        }
    }
}

/** A tap ticks it for today. One that is ticked opens its day, where it can be unticked too. */
@Composable
private fun Step(doing: PlantDoing, move: MoveOver, step: MoveStep) {
    val on = move.steps[step]
    val name = stringResource(step.label)
    val change = stringResource(R.string.plant_actions_step_day, name)
    val day = on?.let { doing.text.fullDate(it) }
    val box: @Composable (Modifier) -> Unit = { modifier ->
        Row(modifier.toggleable(on != null, doing.canEdit && !doing.busy, Role.Checkbox) {
            if (on == null) doing.now(PlantAction.SetStep(move.since, step, null, doing.today)) else doing.openStep(step, on)
        }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // The row says whether it can be tapped, so the box keeps its colours for someone who only reads
            Checkbox(on != null, null)
            Text(name, style = MaterialTheme.typography.bodyLarge)
        }
    }
    val date: @Composable () -> Unit = {
        if (on != null && day != null) {
            if (doing.canEdit) LinkButton(day, { doing.openStep(step, on) }, Modifier.semantics { contentDescription = "$change, $day" }, enabled = !doing.busy)
            else Meta(day)
        }
    }
    if (largeText()) Column {
        box(Modifier.fillMaxWidth())
        Box(Modifier.padding(start = 24.dp)) { date() }
    } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        box(Modifier.weight(1f))
        date()
    }
}

/** How the move to semi-hydro went, for the plant's facts once it has settled. */
@Composable
internal fun movedLine(standing: PlantStanding, text: DiaryText): String? {
    val move = standing.move ?: return null
    val settledOn = move.settledOn ?: return null
    val weeks = move.weeksToSettle ?: return null
    return pluralStringResource(R.plurals.plant_actions_moved_after, weeks, move.to?.let(text::medium) ?: stringResource(R.string.plant_actions_semihydro),
        weeks.toString(), text.fullDate(settledOn))
}
