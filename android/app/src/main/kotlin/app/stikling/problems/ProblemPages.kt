package app.stikling.problems

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.lights.labels
import app.stikling.core.model.Plant
import app.stikling.core.model.ProblemSign
import app.stikling.core.problems.earlierProblems
import app.stikling.core.problems.LeadUpItem
import app.stikling.core.problems.ProblemBook
import app.stikling.core.problems.ProblemRead
import app.stikling.core.today.CloseOutcome
import app.stikling.core.today.ProblemUpdateWrites
import app.stikling.core.today.UpdateTrend
import app.stikling.core.today.lookAgainChoices
import app.stikling.plants.DiaryText
import app.stikling.settings.LocalUnits
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

private val SignGroups = listOf(
    R.string.problems_sign_group_leaves to listOf(
        ProblemSign.YellowLeaves, ProblemSign.BrownTips, ProblemSign.Spots, ProblemSign.PaleLeaves,
        ProblemSign.Speckled, ProblemSign.Sticky, ProblemSign.Curled, ProblemSign.LostVariegation, ProblemSign.LeafDrop,
    ),
    R.string.problems_sign_group_whole to listOf(ProblemSign.Drooping, ProblemSign.Leggy, ProblemSign.PaleNewGrowth),
    R.string.problems_sign_group_stem to listOf(ProblemSign.MushyStem, ProblemSign.RootRot),
    R.string.problems_sign_group_other to listOf(ProblemSign.Sunburn, ProblemSign.Edema, ProblemSign.Other),
)

/** ProblemDetail.razor: what was seen, how it has gone, and how it ended. */
@Composable
internal fun ProblemPage(nav: ProblemNav, book: ProblemBook, row: ProblemRead) {
    val words = nav.words
    val problem = row.problem
    val plant = row.plant
    if (plant == null) {
        Muted(words.text(R.string.problems_problem_gone))
        return
    }
    val closed = problem.closedOn
    Lead(nav, book, row, plant)

    if (nav.canEdit && plant.inCollection) {
        if (closed == null) {
            PrimaryButton(
                words.text(R.string.problems_problem_how_does_it_look), nav.enabled, { nav.open(Pages.update(row.id)) },
                Modifier.fillMaxWidth(),
            )
            SecondaryButton(words.text(R.string.problems_problem_its_over), nav.enabled, { nav.open("close:${row.id}") })
        } else {
            SecondaryButton(words.text(R.string.problems_problem_it_came_back), nav.enabled, {
                nav.save(After.Stay) { reopen(row.id) }
            })
        }
    }

    if (closed == null && plant.inCollection) {
        SecondaryButton(words.text(R.string.symptoms_check_button), nav.enabled, {
            nav.open(Pages.symptoms(plant.id, problem.knownSigns))
        })
    }

    val name = words.name(plant).text
    Heading(words.text(R.string.problems_problem_what_happened_heading))
    fun day(on: LocalDate) = when (on.daysUntil(book.today)) {
        0 -> words.text(R.string.problems_problem_day_today)
        1 -> words.text(R.string.problems_problem_day_yesterday)
        else -> words.date(on)
    }
    Panel {
        Label(words.joined(day(problem.startedOn), words.text(R.string.problems_problem_log_started)))
        Body(words.signs(problem.knownSigns))
        row.note?.takeIf { it.isNotBlank() }?.let { Muted(it) }
        nav.photos?.OnLine(row.openedPhotoIds, name, book.today)
    }
    for (update in row.updates.reversed()) key(update.id) {
        Panel {
            Label(words.joined(day(update.occurredOn), words.text(R.string.problems_problem_log_how_it_looked)))
            words.trend(update.trend)?.let { Body(it) }
            words.actions(update.did).takeIf { it.isNotEmpty() }?.let { Body(it) }
            update.note?.takeIf { it.isNotBlank() }?.let { Muted(it) }
            nav.photos?.OnLine(update.photoIds, name, book.today)
            if (nav.canEdit && plant.inCollection) {
                val change = words.text(R.string.problems_update_change)
                // Every update has the same button, so a screen reader hears which day it is for
                QuietButton(
                    change, nav.enabled, { nav.open(Pages.editUpdate(update.id)) },
                    modifier = Modifier.semantics { contentDescription = "$change, ${words.date(update.occurredOn)}" },
                )
            }
        }
    }
    if (closed != null) {
        Panel {
            Label(words.joined(day(closed), words.text(R.string.problems_problem_log_over)))
            CloseOutcome.entries.firstOrNull { it.name == row.outcome }?.let { Body(words.outcome(it)) }
            nav.photos?.OnLine(row.closedPhotoIds, name, book.today)
        }
    }
    row.leadUp?.let { LeadUp(nav, it, ::day) }
    val past = remember(book, row) { book.earlierProblems(row) }
    if (past.isNotEmpty()) {
        Heading(words.text(R.string.problems_before, words.sign(past.first().shared.first()).lowercase()))
        Muted(words.text(R.string.problems_before_hint))
        for (earlier in past) {
            val who = words.name(earlier.plant)
            OpenRow(who.text, { nav.open(Pages.problem(earlier.id)) }, R.drawable.ic_plants, false, italic = who.italic) {
                if (earlier.shared.size > 1) Muted(words.signs(earlier.shared))
                Muted(words.joined(words.monthYear(earlier.closedOn), words.actions(earlier.did.map { it.name }),
                    words.outcome(earlier.outcome).replaceFirstChar { it.lowercase() }))
            }
        }
    }
    if (nav.canEdit) Foot(nav, row, plant)
}

/** What the history and the care log show from before the problem started. It says nothing about the cause. */
@Composable
private fun LeadUp(nav: ProblemNav, items: List<LeadUpItem>, day: (LocalDate) -> String) {
    val words = nav.words
    val resources = LocalResources.current
    val language = words.text(R.string.today_language)
    val units = LocalUnits.current.copy(danish = language == "da")
    val text = remember(resources, language, units) { DiaryText(resources, language, units.inches) }
    Heading(words.text(R.string.problems_lead_up_heading))
    Muted(words.text(R.string.problems_lead_up_hint))
    if (items.isEmpty()) {
        Muted(words.text(R.string.problems_lead_up_none))
        return
    }
    Panel {
        for (item in items) {
            val said = when (item) {
                is LeadUpItem.History -> text.lines(item.text, item.lines, item.kind, item.event)
                is LeadUpItem.Fed -> text.line(item.line)
                is LeadUpItem.PestNearby -> words.text(R.string.problems_lead_up_pest, words.pest(item.pest), words.name(item.plant).text)
                is LeadUpItem.Reading ->
                    words.text(R.string.problems_lead_up_reading, item.placeName, item.values.labels(units).joinToString(" · "))
            }
            val case = (item as? LeadUpItem.PestNearby)?.caseId
            Column(
                if (case == null) Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
                else Modifier.fillMaxWidth().clickable(enabled = nav.enabled, role = Role.Button) { nav.open(Pages.case(case)) }
                    .heightIn(min = 48.dp),
            ) {
                Label(day(item.day))
                if (case == null) Body(said.orEmpty())
                else Text(
                    said.orEmpty(), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary,
                    textDecoration = TextDecoration.Underline,
                )
            }
        }
    }
}

/** Changing what was seen, and deleting the problem, which can be done also when the plant has left the collection. */
@Composable
private fun Foot(nav: ProblemNav, row: ProblemRead, plant: Plant) {
    val words = nav.words
    var deleting by rememberSaveable { mutableStateOf(false) }
    if (plant.inCollection) {
        SecondaryButton(words.text(R.string.problems_problem_change), nav.enabled, { nav.open(Pages.editProblem(row.id)) })
    }
    QuietButton(words.text(R.string.problems_problem_delete), nav.enabled, { deleting = true }, danger = true)
    if (deleting) {
        val hasPhotos = (row.updates.map { it.photoIds } + listOf(row.openedPhotoIds, row.closedPhotoIds)).any { it.isNotEmpty() }
        val text = if (hasPhotos) R.string.problems_problem_delete_ask_photos else R.string.problems_problem_delete_ask
        Confirm(words.text(text), words.text(R.string.problems_problem_delete), {
            deleting = false
            nav.save { removeProblem(row.id) }
        }) { deleting = false }
    }
}

/** The head of the page, grouped as the web's: the signs, how long, how it has gone, the plant and the note. */
@Composable
private fun Lead(nav: ProblemNav, book: ProblemBook, row: ProblemRead, plant: Plant) {
    val words = nav.words
    val problem = row.problem
    val closed = problem.closedOn
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Title(words.signs(problem.knownSigns))
        // Oldest first, as the web reads them out
        val trends = row.updates.reversed().mapNotNull { update -> UpdateTrend.entries.firstOrNull { it.name == update.trend } }
        if (closed == null) {
            val days = maxOf(0, problem.startedOn.daysUntil(book.today))
            Column(
                Modifier.semantics(mergeDescendants = true) {}.padding(top = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    days.toString(), style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Muted(words.plural(R.plurals.problems_problem_day, days))
            }
        } else {
            Body(words.overAfter(problem.startedOn, closed, row.outcome))
        }
        if (trends.isNotEmpty()) TrendArrows(nav, trends)
        PlantLink(nav, book, plant)
        row.note?.takeIf { it.isNotBlank() }?.let { Body(it) }
    }
}

/** One arrow for each update: up for better, flat for the same, down for worse. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrendArrows(nav: ProblemNav, trends: List<UpdateTrend>) {
    val words = nav.words
    val spoken = words.text(
        R.string.problems_trends_label,
        trends.joinToString(", ") {
            words.text(
                when (it) {
                    UpdateTrend.Better -> R.string.problems_trend_word_better
                    UpdateTrend.Same -> R.string.problems_trend_word_same
                    UpdateTrend.Worse -> R.string.problems_trend_word_worse
                },
            )
        },
    )
    FlowRow(
        Modifier.semantics(mergeDescendants = true) { contentDescription = spoken },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (trend in trends) {
            Icon(
                painterResource(
                    when (trend) {
                        UpdateTrend.Better -> R.drawable.ic_trend_up
                        UpdateTrend.Same -> R.drawable.ic_trend_flat
                        UpdateTrend.Worse -> R.drawable.ic_trend_down
                    },
                ),
                contentDescription = null,
                tint = if (trend == UpdateTrend.Worse) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The plant's name leads to its page, with the room after it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlantLink(nav: ProblemNav, book: ProblemBook, plant: Plant) {
    val words = nav.words
    val name = words.name(plant)
    val room = book.places.nameOf(plant.placeId)
    val open = nav.openPlant?.takeIf { plant.inCollection }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (open == null) {
            Muted(words.joined(name.text, room))
        } else {
            Text(
                name.text,
                Modifier.clickable(role = Role.Button) { open(plant.id) }.heightIn(min = 48.dp)
                    .wrapContentHeight(Alignment.CenterVertically),
                style = MaterialTheme.typography.titleMedium,
                fontStyle = if (name.italic) FontStyle.Italic else null,
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
            )
            room?.let { Muted("· $it") }
        }
    }
}

/** The "Look again" choices, with 0 for no. */
@Composable
internal fun LookAgain(nav: ProblemNav, picked: Int, onPick: (Int) -> Unit) {
    val words = nav.words
    Label(words.text(R.string.problems_sheet_look_again))
    val labels = listOf(
        R.string.problems_sheet_in3_days, R.string.problems_sheet_in_aweek, R.string.problems_sheet_in2_weeks,
    )
    Chips(
        listOf(0 to words.text(R.string.problems_app_no)) + lookAgainChoices.zip(labels) { days, label -> days to words.text(label) },
        { picked == it }, onPick,
    )
}

/** The close sheet: the day it was over, and one button for each way it can end. */
@Composable
internal fun ClosePage(nav: ProblemNav, book: ProblemBook, row: ProblemRead) {
    val words = nav.words
    var day by rememberSaveable { mutableStateOf(book.today.toString()) }
    WatchForm(nav, day)
    val on = LocalDate.parse(day)

    Title(words.text(R.string.problems_problem_how_did_it_end))
    Muted(words.joined(row.plant?.let { words.name(it).text }, words.signs(row.problem.knownSigns)))
    DateButton(
        words.text(R.string.problems_problem_closed_on), on, words.date(on), { day = it.toString() },
        min = row.problem.startedOn, max = book.today,
    )
    for (outcome in CloseOutcome.entries) {
        SecondaryButton(words.outcome(outcome), nav.enabled, {
            nav.save { close(row.id, on, outcome) }
        }, Modifier.fillMaxWidth())
        Muted(words.outcomeHint(outcome))
    }
    QuietButton(words.text(R.string.cancel), nav.enabled, nav.back)
}

/** What can be seen on a plant, under four small headings. */
@Composable
internal fun Signs(nav: ProblemNav, seen: List<ProblemSign>, onPick: (List<ProblemSign>) -> Unit) {
    val words = nav.words
    Heading(words.text(R.string.problems_sheet_what_do_you_see))
    for ((group, options) in SignGroups) {
        Label(words.text(group))
        Chips(
            options.map { it to words.sign(it) }, { it in seen },
            { picked -> onPick(if (picked in seen) seen - picked else seen + picked) },
        )
    }
}

/** ProblemSheet.razor in open mode: something is wrong with a plant. */
@Composable
internal fun ReportPage(nav: ProblemNav, book: ProblemBook, plantId: String) {
    val words = nav.words
    val plant = book.plants.firstOrNull { it.id == plantId && it.inCollection }
    if (plant == null || !nav.canEdit) {
        Muted(words.text(R.string.problems_problem_gone))
        return
    }
    var signs by rememberSaveable { mutableStateOf("") }
    var day by rememberSaveable { mutableStateOf(book.today.toString()) }
    var note by rememberSaveable { mutableStateOf("") }
    var again by rememberSaveable { mutableStateOf(7) }
    val on = LocalDate.parse(day)
    val seen = signs.split(',').filter { it.isNotEmpty() }.map(ProblemSign::valueOf)
    val target = nav.photos?.target(nav.page)
    val hasPhotos = target != null && nav.photos.waitFor(target)
    WatchForm(nav, seen.sorted(), day, note, again, photos = hasPhotos)

    Title(words.text(R.string.problems_problem_somethings_wrong))
    Muted(words.name(plant).text)
    Signs(nav, seen) { signs = it.joinToString(",") { sign -> sign.name } }
    if (seen.isNotEmpty()) {
        SecondaryButton(words.text(R.string.symptoms_check_button), nav.enabled, { nav.open(Pages.symptoms(plant.id, seen)) })
    }
    Muted(words.text(R.string.problems_sheet_bugs_question, "").trim())
    QuietButton(words.text(R.string.problems_sheet_open_pest_case), nav.enabled, { nav.open(Pages.newCase(plant.id)) })
    DateButton(words.text(R.string.problems_sheet_since), on, words.date(on), { day = it.toString() }, max = book.today)
    if (target != null) nav.photos.OnForm(nav, target)
    Field(words.text(R.string.problems_sheet_note), note, { note = it }, lines = 3)
    LookAgain(nav, again) { again = it }
    PrimaryButton(words.text(R.string.problems_app_save), nav.enabled && seen.isNotEmpty(), {
        val look = ProblemUpdateWrites.lookAgainOn(on, again)
        nav.save(After.Open(Pages.problem(""))) { openProblem(plant.id, seen, on, note, look, target) }
    }, Modifier.fillMaxWidth())
    QuietButton(words.text(R.string.cancel), nav.enabled, nav.back)
}
