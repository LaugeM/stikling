package app.stikling.problems

import app.stikling.displayFormats
import android.content.res.Resources
import app.stikling.R
import app.stikling.core.model.Pest
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.model.PestScope
import app.stikling.core.model.PestTreatmentKind
import app.stikling.core.model.Plant
import app.stikling.core.model.ProblemSign
import app.stikling.core.problems.CaseRead
import app.stikling.core.problems.IngredientRead
import app.stikling.core.problems.PlanRead
import app.stikling.core.problems.PlanStepRead
import app.stikling.core.problems.TreatmentRead
import app.stikling.core.text.shownNumber
import app.stikling.core.today.CloseOutcome
import app.stikling.core.today.PestCaseView
import app.stikling.core.today.ProblemText
import app.stikling.core.today.UpdateAction
import app.stikling.core.today.UpdateTrend
import app.stikling.today.SubjectNames
import java.time.format.DateTimeFormatter
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.abs
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/** The texts of the pest and problem screens, worded as the web words them. */
internal class ProblemWords(private val resources: Resources) {
    private val language = resources.getString(R.string.today_language)
    private val locale: Locale = Locale.forLanguageTag(language)
    private val dates = displayFormats.date(resources.getString(R.string.today_format_date), locale)
    private val months = DateTimeFormatter.ofPattern(resources.getString(R.string.problems_short_month_year), locale)
    private val names = SubjectNames(resources)

    fun text(id: Int): String = resources.getString(id)

    fun text(id: Int, vararg args: Any): String = resources.getString(id, *args)

    fun plural(id: Int, count: Int): String = resources.getQuantityString(id, count, count.toString())

    fun joined(vararg parts: String?) = parts.filterNot { it.isNullOrEmpty() }.joinToString(" · ")

    fun date(day: LocalDate): String = dates.format(java.time.LocalDate.ofEpochDay(day.toEpochDays()))

    fun monthYear(day: LocalDate): String = months.format(java.time.LocalDate.ofEpochDay(day.toEpochDays()))

    fun name(plant: Plant) = names.plant(plant)

    fun pest(pest: Pest) = text(
        when (pest) {
            Pest.SpiderMites -> R.string.today_pest_spider_mites
            Pest.Thrips -> R.string.today_pest_thrips
            Pest.FungusGnats -> R.string.today_pest_fungus_gnats
            Pest.Mealybugs -> R.string.today_pest_mealybugs
            Pest.Scale -> R.string.today_pest_scale
            Pest.Aphids -> R.string.today_pest_aphids
            Pest.Whitefly -> R.string.today_pest_whitefly
            Pest.Other -> R.string.today_pest_other
        },
    )

    fun status(status: PestCaseStatus) = text(
        when (status) {
            PestCaseStatus.Active -> R.string.problems_status_treating
            PestCaseStatus.Monitoring -> R.string.problems_status_watching
            PestCaseStatus.Resolved -> R.string.problems_status_resolved
        },
    )

    fun plants(count: Int): String = resources.getQuantityString(R.plurals.today_plants, count, count)

    /** "All plants", "Living room" or "4 plants". */
    fun scope(view: PestCaseView) = when (view.case.scope) {
        PestScope.Everywhere -> text(R.string.today_scope_all_plants)
        PestScope.Room -> view.room ?: text(R.string.today_scope_a_room)
        PestScope.PickedPlants -> plants(view.plants.size)
    }

    fun scopeAndCount(view: PestCaseView) =
        if (view.case.scope == PestScope.PickedPlants) plants(view.plants.size)
        else joined(scope(view), plants(view.plants.size))

    fun due(days: Int, check: Boolean): String = when {
        days == 0 -> text(if (check) R.string.today_check_due_today else R.string.today_due_today)
        days < 0 -> resources.getQuantityString(
            if (check) R.plurals.today_check_overdue else R.plurals.today_due_overdue, abs(days), abs(days).toString(),
        )
        days == 1 -> text(if (check) R.string.today_check_due_tomorrow else R.string.today_due_tomorrow)
        else -> text(if (check) R.string.today_check_due_in else R.string.today_due_in, days.toString())
    }

    /** The due text of a case, or "no treatment yet" rather than counting days overdue since the pests were found. */
    fun due(view: PestCaseView): String =
        if (!view.isCheck && view.last == null && view.isDue && view.stepNumber <= 1) text(R.string.today_due_no_treatment)
        else due(view.daysUntilDue ?: 0, view.isCheck)

    fun daysAgo(days: Int): String = when {
        days <= 0 -> text(R.string.today_days_ago_today)
        days == 1 -> text(R.string.today_days_ago_yesterday)
        else -> text(R.string.today_days_ago_many, days)
    }

    fun duration(days: Int): String = when {
        days < 14 -> plural(R.plurals.problems_duration_day, maxOf(days, 0))
        days < 60 -> plural(R.plurals.problems_duration_week, days / 7)
        days < 730 -> plural(R.plurals.problems_duration_month, days / 30)
        else -> plural(R.plurals.problems_duration_year, days / 365)
    }

    fun sign(sign: ProblemSign) = ProblemText.sign(sign, language)

    /** The signs of a problem as its title, or "A problem" when this version knows none of them. */
    fun signs(signs: List<ProblemSign>) =
        if (signs.isEmpty()) text(R.string.problems_problem_fallback_title) else ProblemText.signs(signs, language)

    fun trend(trend: UpdateTrend) = text(
        when (trend) {
            UpdateTrend.Better -> R.string.problems_trend_better
            UpdateTrend.Same -> R.string.problems_trend_same
            UpdateTrend.Worse -> R.string.problems_trend_worse
        },
    )

    fun trend(stored: String?) = UpdateTrend.entries.firstOrNull { it.name == stored }?.let(::trend)

    fun action(action: UpdateAction) = text(
        when (action) {
            UpdateAction.CutOffLeaves -> R.string.problems_action_cut_off_leaves
            UpdateAction.MovedIt -> R.string.problems_action_moved_it
            UpdateAction.WateredLess -> R.string.problems_action_watered_less
            UpdateAction.WateredMore -> R.string.problems_action_watered_more
            UpdateAction.Repotted -> R.string.problems_action_repotted
            UpdateAction.CutAwayRoots -> R.string.problems_action_cut_away_roots
            UpdateAction.MoreLight -> R.string.problems_action_more_light
            UpdateAction.LessLight -> R.string.problems_action_less_light
        },
    )

    /** "Moved it, watered less", leaving out what a newer version wrote. */
    fun actions(stored: List<String>) = stored.mapNotNull { name -> UpdateAction.entries.firstOrNull { it.name == name } }
        .mapIndexed { i, it -> action(it).let { text -> if (i == 0) text else text.replaceFirstChar { c -> c.lowercase(locale) } } }
        .joinToString(", ")

    fun outcome(outcome: CloseOutcome) = text(
        when (outcome) {
            CloseOutcome.GotBetter -> R.string.problems_outcome_got_better
            CloseOutcome.WentAway -> R.string.problems_outcome_went_away
            CloseOutcome.DidntHelp -> R.string.problems_outcome_didnt_help
            CloseOutcome.Died -> R.string.problems_outcome_died
        },
    )

    fun outcomeHint(outcome: CloseOutcome) = text(
        when (outcome) {
            CloseOutcome.GotBetter -> R.string.problems_problem_got_better_hint
            CloseOutcome.WentAway -> R.string.problems_problem_went_away_hint
            CloseOutcome.DidntHelp -> R.string.problems_problem_didnt_help_hint
            CloseOutcome.Died -> R.string.problems_problem_died_hint
        },
    )

    /** "Over after 3 weeks: got better". */
    fun overAfter(start: LocalDate, end: LocalDate, outcome: String?): String {
        val lasted = duration(maxOf(0, start.daysUntil(end)))
        val how = CloseOutcome.entries.firstOrNull { it.name == outcome }?.let(::outcome)
        return if (how == null) text(R.string.problems_over_after, lasted)
        else text(R.string.problems_over_after_outcome, lasted, how.replaceFirstChar { it.lowercase(locale) })
    }

    fun stepName(step: PlanStepRead) = step.what?.trim()?.ifEmpty { null } ?: text(R.string.problems_case_step)

    fun summary(plan: PlanRead): String {
        val days = plan.steps.sumOf { it.daysAfter }
        val steps = plural(R.plurals.problems_plan_steps, plan.steps.size)
        val summary = if (days > 0) {
            text(R.string.problems_plan_summary, steps, plural(R.plurals.problems_duration_day, days))
        } else {
            steps
        }
        val again = plan.repeatAfterDays ?: 0
        return if (again >= 1) {
            text(R.string.problems_plan_summary_repeats, summary, plural(R.plurals.problems_duration_day, again))
        } else {
            summary
        }
    }

    /** What a line of a case's history says was done. */
    fun done(case: CaseRead, row: TreatmentRead): String {
        val treatment = row.treatment
        val what = row.what?.trim()?.ifEmpty { null }
        return when {
            treatment.skipped -> case.steps.firstOrNull { it.id == treatment.planStepId?.lowercase() }
                ?.let { text(R.string.problems_case_skipped_step, stepName(it)) }
                ?: text(R.string.problems_case_skipped_astep)
            treatment.kind == PestTreatmentKind.Checked -> text(R.string.problems_case_what_checked)
            treatment.kind == PestTreatmentKind.TrapCount -> treatment.onTrap?.let {
                text(
                    if (row.newTrap) R.string.problems_case_counted_trap_then_new else R.string.problems_case_counted_trap,
                    it.toString(),
                )
            } ?: text(R.string.problems_case_put_up_trap)
            row.isRelease -> what?.let { text(R.string.problems_case_released, it) }
                ?: text(R.string.problems_case_released_plain)
            else -> row.what?.takeIf { it.isNotBlank() } ?: text(R.string.problems_case_what_treated)
        }
    }

    /** "Soft soap, 10 ml/L", or just the name when no amount was given. */
    fun ingredient(ingredient: IngredientRead): String {
        val amount = ingredient.amount?.toBigDecimalOrNull() ?: return ingredient.name.trim()
        val measured = when (ingredient.unit) {
            "Grams" -> "${number(amount)} g"
            "Drops" -> text(
                if (amount.compareTo(java.math.BigDecimal.ONE) == 0) R.string.problems_dose_drops_one
                else R.string.problems_dose_drops_other,
                number(amount),
            )
            else -> "${number(amount)} ml"
        }
        val per = ingredient.per.toBigDecimalOrNull() ?: return ingredient.name.trim()
        val litres = ingredient.perUnit != "Millilitres"
        val rate = if (litres && per.compareTo(java.math.BigDecimal.ONE) == 0) "$measured/L"
        else text(R.string.problems_dose_rate, measured, number(per), if (litres) "L" else "ml")
        return "${ingredient.name.trim()}, $rate"
    }

    private fun number(value: java.math.BigDecimal) =
        shownNumber(value.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString(), language)
}
