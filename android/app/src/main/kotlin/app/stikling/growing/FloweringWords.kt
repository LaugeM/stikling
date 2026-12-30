package app.stikling.growing

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.flowering.DatePrecision
import app.stikling.core.flowering.precision
import app.stikling.core.flowering.FlowerStage
import app.stikling.core.model.FloweringStage
import app.stikling.core.model.LooseDate
import app.stikling.core.shelves.Variegation
import app.stikling.core.today.FloweringNow
import app.stikling.core.today.FloweringPeriod
import app.stikling.plants.DiaryText
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import kotlinx.datetime.toJavaLocalDate

/** Says what a flowering was, in the words the web uses. */
internal class FloweringWords(private val resources: Resources, language: String) {
    private val locale = Locale.forLanguageTag(language)
    val days = DiaryText(resources, language)

    private fun text(id: Int, vararg args: Any) = resources.getString(id, *args)
    private fun format(day: LocalDate, pattern: Int) = DateTimeFormatter.ofPattern(text(pattern), locale).format(day.toJavaLocalDate())

    fun monthName(month: Int): String = Month.of(month).getDisplayName(TextStyle.FULL_STANDALONE, locale)

    /** A year, a month with its year, or a day. */
    fun written(date: LooseDate) = when (date.precision) {
        DatePrecision.Year -> date.text.trim()
        DatePrecision.Month -> format(date.start, R.string.week_screen_month_year)
        DatePrecision.Day -> format(date.start, R.string.week_screen_day_year)
    }

    /** The same, but a day in [year] goes without it. */
    private fun within(date: LooseDate, year: Int) =
        if (date.precision == DatePrecision.Day && date.start.year == year) format(date.start, R.string.week_screen_short_day) else written(date)

    fun stage(stage: FloweringStage) = text(when (stage) {
        FloweringStage.Buds -> R.string.growing_stage_buds
        FloweringStage.InFlower -> R.string.growing_stage_in_flower
        FloweringStage.Done -> R.string.growing_stage_done
    })

    fun marked(stage: FlowerStage) = text(when (stage) {
        FlowerStage.Buds -> R.string.growing_marked_buds
        FlowerStage.InFlower -> R.string.growing_marked_in_flower
        FlowerStage.Done -> R.string.growing_marked_done
    })

    fun badge(stage: FloweringStage) = text(if (stage == FloweringStage.Buds) R.string.growing_badge_bud else R.string.growing_badge_flower)

    private fun since(period: FloweringPeriod, year: Int) = period.inFlower.let { flowers ->
        if (flowers != null) text(R.string.growing_since_flower, within(flowers, year))
        else text(R.string.growing_since_bud, within(checkNotNull(period.buds), year))
    }

    /** Every date is named, so nothing is guessed. The year it began in stands beside it. */
    fun describe(period: FloweringPeriod): String {
        val year = period.start.start.year
        if (period.isOpen) return since(period, year)
        val (buds, flowers, done) = Triple(period.buds, period.inFlower, period.done)
        return listOfNotNull(
            buds?.let { text(R.string.growing_was_spike, within(it, year)) },
            when {
                flowers != null && done != null -> text(R.string.growing_was_flower_to, within(flowers, year), within(done, year))
                flowers != null -> text(R.string.growing_was_flower_from, within(flowers, year))
                done != null -> text(if (buds == null) R.string.growing_was_done_flowering else R.string.growing_was_done, within(done, year))
                else -> null
            },
        ).joinToString(", ").replaceFirstChar { it.titlecase(locale) }
    }

    /** Ask about an old mark without turning its month or year into the first day of that period. */
    fun stillFlowering(now: FloweringNow, today: LocalDate): String {
        val date = now.period.lastMarkedOn
        val buds = now.stage == FloweringStage.Buds
        if (date.precision == DatePrecision.Day)
            return text(if (buds) R.string.growing_still_bud else R.string.growing_still_flower, days.date(date.start, today))
        val known = if (date.precision == DatePrecision.Month) monthName(date.start.month.number) else written(date)
        return text(if (buds) R.string.growing_still_bud_in else R.string.growing_still_flower_in, known)
    }

    /** The small line under Flowering in the menu. */
    fun hint(now: FloweringNow?, today: LocalDate) = if (now == null) text(R.string.growing_menu_hint) else since(now.period, today.year)

    fun rating(rating: Variegation) = text(ratingName(rating))
}

internal fun ratingName(rating: Variegation) = when (rating) {
    Variegation.Reverted -> R.string.history_variegation_reverted
    Variegation.Low -> R.string.history_variegation_low
    Variegation.Medium -> R.string.history_variegation_medium
    Variegation.High -> R.string.history_variegation_high
    Variegation.AllWhite -> R.string.history_variegation_all_white
}
