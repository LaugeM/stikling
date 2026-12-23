package app.stikling.careintervals

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.care.CareIntervalProblem
import app.stikling.core.care.CareKind
import app.stikling.core.model.CareInterval
import app.stikling.core.model.CareScope
import app.stikling.core.model.Feed
import app.stikling.core.model.IntervalUnit
import app.stikling.core.model.OwnCareKind
import app.stikling.core.model.Plant
import app.stikling.core.today.CareIntervals
import app.stikling.core.today.Places
import kotlinx.datetime.LocalDate
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

internal object CareIntervalTexts {
    fun locale(language: String): Locale =
        if (language.substringBefore('-').equals("da", ignoreCase = true)) Locale.forLanguageTag("da-DK")
        else Locale.ENGLISH

    fun everyText(resources: Resources, every: Int, unit: IntervalUnit): String {
        val plural = when (unit) {
            IntervalUnit.Days -> R.plurals.ci_every_days
            IntervalUnit.Weeks -> R.plurals.ci_every_weeks
            IntervalUnit.Months -> R.plurals.ci_every_months
            IntervalUnit.Years -> R.plurals.ci_every_years
        }
        return resources.getQuantityString(plural, every, every)
    }

    fun everyCapitalized(resources: Resources, every: Int, unit: IntervalUnit, locale: Locale): String =
        everyText(resources, every, unit).replaceFirstChar { it.titlecase(locale) }

    fun monthName(month: Int, locale: Locale): String =
        Month.of(month.coerceIn(1, 12)).getDisplayName(TextStyle.FULL_STANDALONE, locale)

    fun monthsText(resources: Resources, fromMonth: Int?, toMonth: Int?, locale: Locale, overNewYear: Boolean = false): String? {
        if (fromMonth == null || toMonth == null) return null
        val from = monthName(fromMonth, locale)
        val to = monthName(toMonth, locale)
        return if (overNewYear && toMonth < fromMonth) {
            resources.getString(R.string.ci_months_over_new_year, from, to)
        } else {
            resources.getString(R.string.ci_months_from_to, from, to)
        }
    }

    fun kindLabel(resources: Resources, kind: CareKind): String = resources.getString(
        when (kind) {
            CareKind.Fertilised -> R.string.ci_kind_fertilised
            CareKind.Flushed -> R.string.ci_kind_flushed
            CareKind.Repotted -> R.string.ci_kind_repotted
            CareKind.Pruned -> R.string.ci_kind_pruned
            CareKind.Rotated -> R.string.ci_kind_rotated
            CareKind.LeavesCleaned -> R.string.ci_kind_leaves_cleaned
            CareKind.Harvested -> R.string.ci_kind_harvested
            else -> R.string.ci_kind_rotated
        },
    )

    fun unitLabel(resources: Resources, unit: IntervalUnit): String = resources.getString(
        when (unit) {
            IntervalUnit.Days -> R.string.ci_unit_days
            IntervalUnit.Weeks -> R.string.ci_unit_weeks
            IntervalUnit.Months -> R.string.ci_unit_months
            IntervalUnit.Years -> R.string.ci_unit_years
        },
    )

    fun intervalTitle(
        resources: Resources,
        interval: CareInterval,
        ownKinds: Map<String, OwnCareKind>,
        feeds: Map<String, Feed>,
        language: String,
    ): String {
        val ownName = interval.ownKindId?.let { id ->
            ownKinds[id]?.name ?: resources.getString(R.string.ci_removed_kind)
        }
        val feedName = interval.feedId?.let { id -> feeds[id]?.name }
        return CareIntervals.label(interval.kind, ownName, feedName, language)
    }

    fun intervalDetail(
        resources: Resources,
        interval: CareInterval,
        plants: List<Plant>,
        places: Places,
        ownKinds: Map<String, OwnCareKind>,
        language: String,
    ): String {
        val locale = locale(language)
        if (CareIntervals.countsAsWatering(interval, ownKinds)) {
            val name = interval.ownKindId?.let { ownKinds[it]?.name }.orEmpty()
            return resources.getString(R.string.ci_off_counts_as_watering, name)
        }
        val parts = mutableListOf(everyCapitalized(resources, interval.every, interval.unit, locale))
        monthsText(resources, interval.fromMonth, interval.toMonth, locale)?.let { parts += it }
        parts += coversText(resources, interval, plants, places, language)
        return parts.joinToString(" · ")
    }

    fun coversText(
        resources: Resources,
        interval: CareInterval,
        plants: List<Plant>,
        places: Places,
        language: String,
    ): String {
        val count = CareIntervals.plantsIn(interval, plants, places, language).size
        return when (interval.scope) {
            CareScope.Everywhere -> resources.getString(
                if (interval.onlySemiHydro) R.string.ci_covers_semi_hydro else R.string.ci_covers_all,
                count,
            )
            CareScope.Room -> resources.getString(
                R.string.ci_covers_room,
                places.nameOf(interval.placeId) ?: resources.getString(R.string.ci_covers_a_room),
                count,
            )
            CareScope.Tag -> resources.getString(
                R.string.ci_covers_tag,
                interval.tag.orEmpty(),
                plantsCount(resources, count),
            )
            CareScope.PickedPlants -> plantsCount(resources, count)
        }
    }

    fun plantsCount(resources: Resources, count: Int): String =
        resources.getQuantityString(R.plurals.ci_plants, count, count)

    fun firstDueText(
        resources: Resources,
        earliest: LocalDate,
        latest: LocalDate,
        today: LocalDate,
        locale: Locale,
    ): String {
        fun formatDay(day: LocalDate): String {
            val pattern = resources.getString(
                if (day.year != today.year) R.string.ci_day_month_year_long else R.string.ci_day_month_long,
            )
            return DateTimeFormatter.ofPattern(pattern, locale)
                .format(java.time.LocalDate.of(day.year, day.month.ordinal + 1, day.day))
        }
        return when {
            earliest == latest -> resources.getString(R.string.ci_first_due, formatDay(earliest))
            earliest.month == latest.month && earliest.year == latest.year ->
                resources.getString(R.string.ci_first_due_same_month, earliest.day.toString(), formatDay(latest))
            else -> resources.getString(R.string.ci_first_due_range, formatDay(earliest), formatDay(latest))
        }
    }

    fun problemText(resources: Resources, problem: CareIntervalProblem): String = resources.getString(
        when (problem) {
            CareIntervalProblem.NotWatering -> R.string.ci_error_not_watering
            CareIntervalProblem.FeedOnly -> R.string.ci_error_feed_only
            CareIntervalProblem.EveryAtLeastOne -> R.string.ci_error_every
            CareIntervalProblem.BothMonths -> R.string.ci_error_both_months
            CareIntervalProblem.MonthRange -> R.string.ci_error_month_range
            CareIntervalProblem.SemiHydroEverywhere -> R.string.ci_error_semi_hydro
            CareIntervalProblem.PickRoom -> R.string.ci_error_pick_room
            CareIntervalProblem.PickTag -> R.string.ci_error_pick_tag
            CareIntervalProblem.PickPlant -> R.string.ci_error_pick_plant
        },
    )

    fun careIcon(kind: CareKind): Int = when (kind) {
        CareKind.Repotted -> R.drawable.ic_care_repot
        CareKind.Fertilised -> R.drawable.ic_care_feed
        else -> R.drawable.ic_sprout
    }
}
