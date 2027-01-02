package app.stikling.problems

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.model.PestScope
import app.stikling.core.model.PestTreatmentKind
import app.stikling.core.model.Plant
import app.stikling.core.problems.CaseRead
import app.stikling.core.problems.ProblemBook
import app.stikling.core.problems.trapCatches
import app.stikling.core.today.CaseWrites
import app.stikling.core.today.eatingWaitUntil
import app.stikling.core.today.caughtOnTrap
import app.stikling.mentions.LinkedNote
import kotlinx.datetime.daysUntil

/** PestCaseDetail.razor: how the case stands, its plan, its history and the plants it covers. */
@Composable
internal fun CasePage(nav: ProblemNav, book: ProblemBook, case: CaseRead) {
    val words = nav.words
    val view = case.view
    val pest = view.case.pest
    val editor = nav.canEdit
    val open = view.case.isOpen
    // How many catches there were when the count under way was started. A count that added one can lead to a question.
    var countedFrom by rememberSaveable { mutableStateOf<Int?>(null) }
    // Treating again answers it, so it isn't asked about the same count when the case is watched once more
    LaunchedEffect(view.isCheck, countedFrom) { if (!view.isCheck) countedFrom = null }

    Title(words.pest(pest))
    Muted(words.text(R.string.problems_case_scope_found, words.scope(view), words.date(view.case.startedOn)))
    PestCaseGuide(pest)
    app.stikling.guides.PestOutsideLink(pest)
    Badge(words.status(view.case.status))
    view.cleanDays?.let { Body(words.text(R.string.problems_case_clean_days, it.toString(), view.cleanTarget.toString())) }

    if (editor) {
        val round = nav.hasTreatmentPages && open && !view.isCheck && view.plants.size >= 2
        if (round) {
            val latest = case.treatments.filter { !it.treatment.skipped && !it.isRelease &&
                it.treatment.kind == PestTreatmentKind.Treated && it.treatment.occurredOn == book.today && it.treatedPlantIds != null }
                .maxWithOrNull(compareBy({ it.treatment.createdAt }, { it.treatment.updatedAt }))
            val ticked = latest?.treatedPlantIds?.toSet().orEmpty()
            val count = view.plants.count { it.id.lowercase() in ticked }
            val started = latest != null && count < view.plants.size
            PrimaryButton(words.text(if (started) R.string.treatment_screen_continue else R.string.treatment_screen_start),
                nav.enabled, { nav.open("round:${case.id}") }, Modifier.fillMaxWidth())
            Muted(if (started) androidx.compose.ui.res.pluralStringResource(R.plurals.treatment_screen_today,
                view.plants.size, count, view.plants.size) else words.text(R.string.treatment_screen_hint))
            SecondaryButton(words.text(R.string.treatment_screen_other), nav.enabled, { nav.open(Pages.treat(case.id)) })
        } else if (open) {
            PrimaryButton(
                words.text(if (view.isCheck) R.string.problems_case_log_check else R.string.problems_case_log_treatment),
                nav.enabled, { nav.open(Pages.treat(case.id)) }, Modifier.fillMaxWidth(),
            )
        }
        Buttons {
            if (view.isCheck) {
                SecondaryButton(words.text(R.string.problems_case_found_some), nav.enabled, {
                    countedFrom = null
                    nav.open("found:${case.id}")
                })
            }
            if (view.case.status == PestCaseStatus.Active && !view.case.planRunning) {
                if (nav.hasTreatmentPages) SecondaryButton(words.text(R.string.treatment_screen_make_plan), nav.enabled, { nav.open("makePlan:${case.id}") })
                if (book.plans.isNotEmpty()) SecondaryButton(words.text(R.string.problems_case_follow_plan), nav.enabled, { nav.open("follow:${case.id}") })
            }
            QuietButton(words.text(R.string.problems_app_edit), nav.enabled, { nav.open("edit:${case.id}") })
        }
    }

    if (nav.photos != null && case.photos.isNotEmpty()) {
        Panel {
            Heading(words.text(R.string.plant_form_photos))
            nav.photos.OfCase(nav, case.photos, case.photos)
        }
    }

    val cleanDays = view.cleanDays
    if (open && cleanDays != null && cleanDays >= view.cleanTarget) {
        Panel {
            val weeks = view.cleanTarget / 7
            if (view.readyToResolve) {
                Body(words.plural(R.plurals.problems_case_clean_ready, weeks))
                if (editor) {
                    PrimaryButton(words.text(R.string.problems_case_resolve), nav.enabled, {
                        nav.save(After.CaseNotice(R.string.case_notice_resolved)) { resolve(case.id) }
                    })
                }
            } else {
                Body(words.plural(R.plurals.problems_case_clean_check, weeks))
            }
        }
    }

    if (view.case.planStartedOn != null && view.case.planSteps.isNotEmpty()) PlanPanel(nav, case)
    Details(nav, book, case)
    case.notes?.takeIf { it.isNotBlank() }?.let { notes ->
        Panel {
            Heading(words.text(R.string.problems_case_edit_notes))
            Body(notes)
        }
    }
    TrapPanel(nav, case, countedFrom) { countedFrom = it }
    History(nav, book, case)
    PlantsPanel(nav, book, case)
    CaseNeighbourPanel(nav, book, case)
    if (editor) DeleteCase(nav, case)
}

@Composable
private fun PlanPanel(nav: ProblemNav, case: CaseRead) {
    val words = nav.words
    val view = case.view
    val shown = remember(case.stored) { CaseWrites.planToStop(case.stored) }
    var stopping by rememberSaveable { mutableStateOf<String?>(null) }
    Panel {
        Heading(words.text(R.string.problems_case_plan_heading, view.case.planName.orEmpty()))
        if ((view.case.planRepeatAfterDays ?: 0) >= 1) Muted(words.text(R.string.problems_case_round, view.round.toString()))
        case.steps.forEachIndexed { index, step ->
            if (index > 0) HorizontalDivider()
            val current = view.step?.id?.lowercase() == step.id
            val done = case.treatments.firstOrNull {
                it.treatment.planStepId?.lowercase() == step.id && maxOf(1, it.treatment.planRound) == view.round
            }
            val due = view.nextDue
            val days = view.daysUntilDue
            val whenText = when {
                done != null && done.treatment.skipped -> words.text(R.string.problems_case_step_skipped)
                done != null -> words.date(done.treatment.occurredOn)
                current && due != null && days != null -> words.joined(words.due(days, false), words.date(due))
                !view.case.planRunning -> words.text(R.string.problems_case_step_not_done)
                index == 0 -> words.text(R.string.problems_case_step_start_day)
                else -> words.plural(R.plurals.problems_case_step_after, step.daysAfter)
            }
            Column {
                if (current) Label(words.stepName(step)) else Body(words.stepName(step))
                Muted(whenText)
                step.notes?.takeIf { it.isNotBlank() }?.let { Muted(it) }
            }
            if (current && nav.canEdit) {
                Buttons {
                    PrimaryButton(words.text(R.string.problems_case_log_step), nav.enabled, { nav.open(Pages.step(case.id, step.id, view.round)) })
                    SecondaryButton(words.text(R.string.problems_case_skip), nav.enabled, {
                        nav.save(After.CaseNotice(R.string.case_notice_skipped)) { skip(case.id, step.id, view.round) }
                    })
                    SecondaryButton(words.text(R.string.problems_case_move), nav.enabled, { nav.open(Pages.move(case.id, step.id, view.round)) })
                }
            }
        }
        val doneOn = view.planDoneOn
        val stopped = view.case.planStoppedOn
        if (doneOn != null) {
            Muted(
                if (view.planDone) words.text(R.string.problems_case_last_step_today)
                else words.text(R.string.problems_case_last_step_from, words.date(doneOn)),
            )
        } else if (stopped != null) {
            Muted(words.text(
                if (view.case.status == PestCaseStatus.Resolved) R.string.problems_case_plan_stopped_closed
                else R.string.problems_case_plan_stopped,
                words.date(stopped),
            ))
        }
        if (shown != null && nav.canEdit) {
            QuietButton(words.text(R.string.problems_case_stop_plan), nav.enabled, { stopping = shown })
        }
    }
    if (shown != null && stopping == shown && nav.canEdit) {
        Confirm(
            words.plural(R.plurals.problems_case_stop_confirm, view.case.intervalDays),
            words.text(R.string.problems_case_stop_plan),
            onConfirm = {
                stopping = null
                nav.save(After.CaseNotice(R.string.case_notice_stop)) { stopPlan(case.id, shown) }
            },
            onDismiss = { stopping = null },
        )
    }
}

/** What the case covers and when it wants something next. */
@Composable
private fun Details(nav: ProblemNav, book: ProblemBook, case: CaseRead) {
    val words = nav.words
    val view = case.view
    Panel {
        Detail(words.text(R.string.problems_case_covers), words.scopeAndCount(view))
        when {
            view.isCheck -> Detail(
                words.text(R.string.problems_case_checking), words.plural(R.plurals.problems_case_every, CHECK_EVERY_DAYS),
            )
            view.case.planRunning -> Detail(
                words.text(R.string.problems_case_treating),
                words.text(R.string.problems_case_following, view.case.planName.orEmpty()),
            )
            else -> Detail(
                words.text(R.string.problems_case_treating),
                words.plural(R.plurals.problems_case_every, view.case.intervalDays),
            )
        }
        // Before the first treatment there's no rhythm yet, so a date for the next would only confuse
        val untreated = view.case.isOpen && !view.isCheck && view.last == null
        if (!untreated || view.step != null || view.planDoneOn != null) {
            val due = view.nextDue
            val days = view.daysUntilDue
            Detail(
                words.text(R.string.problems_case_next),
                when {
                    due != null && days != null -> words.joined(words.due(days, view.isCheck), words.date(due))
                    view.planDoneOn != null && view.case.isOpen -> words.text(R.string.problems_case_plan_done)
                    else -> words.text(R.string.problems_case_nothing_due)
                },
                alert = view.isDue,
            )
        }
        case.treatments.firstOrNull { it.isRelease }?.let { released ->
            val on = released.treatment.occurredOn
            Detail(
                words.text(R.string.problems_case_last_release),
                words.joined(words.daysAgo(maxOf(0, on.daysUntil(book.today))), words.date(on)),
            )
        }
        val last = view.last?.let { last -> case.treatments.firstOrNull { it.treatment.id == last.id } }
        Detail(
            words.text(R.string.problems_case_last),
            last?.let { words.joined(words.date(it.treatment.occurredOn), words.done(case, it)) }
                ?: words.text(R.string.problems_case_no_treatments),
        )
        // Only while the wait is still running: a day before the day it ends is inside it
        view.eatingWaitUntil?.takeIf { book.today < it }?.let {
            Detail(words.text(R.string.problems_case_wait_before_eating), words.text(R.string.problems_wait_until, words.date(it)))
        }
    }
}

private const val CHECK_EVERY_DAYS = 7

@Composable
private fun Detail(label: String, value: String, alert: Boolean = false) {
    Column {
        Muted(label)
        if (alert) Alert(value) else Body(value)
    }
}

/** The sticky trap: a pest that flies into traps has it from the start, any other once a trap is counted. */
@Composable
private fun TrapPanel(nav: ProblemNav, case: CaseRead, countedFrom: Int?, onCount: (Int?) -> Unit) {
    val words = nav.words
    val view = case.view
    val counts = case.treatments.filter { it.treatment.kind == PestTreatmentKind.TrapCount }
    val shown = counts.isNotEmpty() || view.case.isOpen && caughtOnTrap(view.case.pest)
    val canCount = nav.canEdit && view.case.isOpen
    val catches = remember(case) { case.trapCatches }
    val count = {
        onCount(catches.size)
        nav.open("trap:${case.id}")
    }
    if (!shown) {
        if (canCount) QuietButton(words.text(R.string.problems_case_count_sticky_trap), nav.enabled, count)
        return
    }
    Panel {
        Heading(words.text(R.string.problems_case_sticky_trap))
        when {
            counts.isEmpty() -> Muted(words.text(R.string.problems_case_trap_intro, words.pest(view.case.pest)))
            catches.isEmpty() -> Muted(words.text(R.string.problems_case_new_trap_up))
            else -> Body(words.caught(catches.last()))
        }
        // New ones on the trap while the case is only watched. Only a count that added a catch can have found any.
        if (canCount && view.isCheck && countedFrom != null && catches.size > countedFrom && catches.last().caught > 0) {
            Body(words.text(if (catches.last().caught == 1) R.string.trap_catches_ask_one else R.string.trap_catches_ask_many))
            Buttons {
                PrimaryButton(words.text(R.string.trap_catches_treat_again), nav.enabled, {
                    onCount(null)
                    nav.save(After.TreatIfActive(case.id)) { treatAgain(case.id) }
                })
                QuietButton(words.text(R.string.trap_catches_not_now), nav.enabled, { onCount(null) })
            }
        }
        TrapChart(words, catches)
        if (canCount) {
            SecondaryButton(words.text(R.string.problems_case_count_trap), nav.enabled, count)
        }
    }
}

@Composable
private fun History(nav: ProblemNav, book: ProblemBook, case: CaseRead) {
    val words = nav.words
    val view = case.view
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    Panel {
        Heading(
            words.text(
                if (case.treatments.any { it.treatment.kind != PestTreatmentKind.Treated }) {
                    R.string.problems_case_treatments_and_checks
                } else {
                    R.string.problems_case_treatments
                },
            ),
        )
        if (case.treatments.isEmpty()) Muted(words.text(R.string.problems_case_nothing_logged))
        case.treatments.forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider()
            Column {
                Body(words.done(case, row))
                Muted(words.date(row.treatment.occurredOn))
                row.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                    // The names the note chose are links to their records, when those still exist
                    if (row.mentions.isEmpty()) Muted(notes) else LinkedNote(notes, row.mentions)
                }
                // The recipe as it was that day, not as it is now
                if (row.ingredients.isNotEmpty()) Muted(row.ingredients.joinToString(" · ") { words.ingredient(it) })
                if (view.eatingWaitUntil != null) {
                    row.treatment.eatingWaitUntil?.takeIf { book.today < it }?.let { until ->
                        Muted(words.text(R.string.problems_wait_until, words.date(until)))
                    }
                }
                nav.photos?.OfCase(nav, case.photos.filter { it.treatmentId == row.treatment.id.lowercase() }, case.photos)
                val ids = row.treatedPlantIds
                if (nav.hasTreatmentPages && ids != null && row.treatment.kind == PestTreatmentKind.Treated) {
                    val count = view.plants.count { it.id.lowercase() in ids }
                    val progress = androidx.compose.ui.res.pluralStringResource(R.plurals.treatment_screen_treated,
                        view.plants.size, count, view.plants.size)
                    val recent = row.treatment.occurredOn.daysUntil(book.today) <= 2
                    if (recent) Muted(progress)
                    QuietButton(if (recent) words.text(R.string.treatment_screen_tick_more) else progress, nav.enabled,
                        { nav.open("ticks:${case.id}:${row.treatment.id}") })
                }
                if (nav.canEdit) {
                    QuietButton(words.text(R.string.problems_app_remove), nav.enabled, { removing = row.treatment.id }, danger = true)
                }
            }
        }
    }
    val row = case.treatments.firstOrNull { it.treatment.id == removing } ?: return
    val question = words.text(
        when (row.treatment.kind) {
            PestTreatmentKind.Checked -> R.string.problems_case_remove_check_confirm
            PestTreatmentKind.TrapCount -> R.string.problems_case_remove_trap_count_confirm
            PestTreatmentKind.Treated -> R.string.problems_case_remove_treatment_confirm
        },
    )
    Confirm(
        if (row.photos > 0) "$question ${words.text(R.string.problems_case_remove_photos_stay)}" else question,
        words.text(R.string.problems_app_remove),
        onConfirm = {
            removing = null
            nav.save(After.Stay) { removeTreatment(row.treatment.id) }
        },
        onDismiss = { removing = null },
    )
}

private const val FOLD_AFTER = 6

/** The plants the case covers, the ones the pest was seen on first, with the Seen here switch. */
@Composable
private fun PlantsPanel(nav: ProblemNav, book: ProblemBook, case: CaseRead) {
    val words = nav.words
    val view = case.view
    var all by rememberSaveable { mutableStateOf(false) }
    Panel {
        Heading(words.text(R.string.problems_case_plants))
        if (view.plants.isEmpty()) {
            Muted(
                words.text(
                    if (view.case.scope == PestScope.Room) R.string.problems_case_nothing_in_room
                    else R.string.problems_case_no_plants,
                ),
            )
        }
        val found = view.case.foundOnPlantIds
        val ordered = view.plants.sortedBy { if (it.id in found) 0 else 1 }
        val seenCount = ordered.count { it.id in found }
        val folds = ordered.size - seenCount > FOLD_AFTER
        val shown = if (folds && !all) ordered.take(seenCount + FOLD_AFTER) else ordered
        shown.forEachIndexed { index, plant ->
            if (index > 0) HorizontalDivider()
            PlantLine(nav, book, case, plant, plant.id in found)
        }
        if (view.plants.isNotEmpty() && view.case.isOpen && found.isEmpty() && nav.canEdit) Muted(words.text(R.string.pleje_case_seen_hint))
        if (view.plants.isNotEmpty() && view.case.scope != PestScope.PickedPlants) Muted(words.text(R.string.pleje_case_plants_hint))
        if (folds && !all) {
            QuietButton(words.text(R.string.problems_case_show_all_plants, ordered.size.toString()), true, { all = true })
        }
    }
}

@Composable
private fun PlantLine(nav: ProblemNav, book: ProblemBook, case: CaseRead, plant: Plant, seen: Boolean) {
    val words = nav.words
    val name = words.name(plant).text
    Row(
        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            PlantLink(nav, book, plant)
        }
        val label = words.text(R.string.problems_case_seen_here)
        if (case.view.case.isOpen && nav.canEdit) {
            Chips(
                listOf(Unit to label), { seen },
                {
                    nav.save(if (seen) After.Stay else After.CaseNotice(R.string.case_notice_seen, name)) {
                        if (seen) seen(case.id, emptyList(), listOf(plant.id)) else seen(case.id, listOf(plant.id), emptyList())
                    }
                },
                enabled = nav.enabled,
                description = "$label, $name",
            )
        } else if (seen) {
            Badge(label)
        }
    }
}

@Composable
private fun DeleteCase(nav: ProblemNav, case: CaseRead) {
    val words = nav.words
    var asking by rememberSaveable { mutableStateOf(false) }
    QuietButton(words.text(R.string.problems_case_delete), nav.enabled, { asking = true }, danger = true)
    if (asking) {
        Confirm(
            words.text(R.string.problems_case_delete_confirm),
            words.text(R.string.problems_app_delete),
            onConfirm = {
                asking = false
                nav.save(After.Back) { deleteCase(case.id) }
            },
            onDismiss = { asking = false },
        )
    }
}
