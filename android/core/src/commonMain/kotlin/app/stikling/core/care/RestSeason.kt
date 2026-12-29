package app.stikling.core.care

import app.stikling.core.today.sortName
import kotlinx.datetime.LocalDate

/**
 * When Today asks whether a plant has gone dormant. Only plants with a growing season of Summer
 * or Winter are asked, as most houseplants don't rest. The asking runs over a window of days
 * that starts a little before the rest usually does.
 */
object RestSeason {
    /** How many days the asking window lasts. */
    const val WINDOW_DAYS = 90

    /** How many days before the day it went dormant last time the window starts. */
    const val LEAD_DAYS = 14

    /** How long before the usual start a past rest still counts as one of its season. */
    const val LEARN_BEFORE_DAYS = 60

    /**
     * The first day of the window that [today] falls in, or null when it's outside the window or
     * the plant has no season to ask about. The window starts on a default day for the season:
     * 1 November for a plant that rests in winter and 1 June for one that rests in summer, and
     * the other way round in the south (1 May and 1 December). A plant that went dormant earlier
     * than that moves it earlier, to [LEAD_DAYS] before the latest day it went dormant. A rest
     * that came later never moves it later, and one far from its season is left out.
     */
    fun windowStart(
        plant: PlantCareSubject,
        periods: DormantPeriods,
        hemisphere: Hemisphere,
        today: LocalDate,
    ): LocalDate? {
        val season = plant.growingSeason
        if (season != GrowingSeason.Summer && season != GrowingSeason.Winter) return null

        val restsInWinter = season == GrowingSeason.Summer
        val north = hemisphere == Hemisphere.Northern
        var month = when {
            restsInWinter && north -> 11
            restsInWinter -> 5
            north -> 6
            else -> 12
        }
        var day = 1

        // Answering late one year mustn't push next year's question past the rest, so a past rest
        // only moves the window earlier. One far from its season is left out.
        val starts = periods.starts
        if (starts.isNotEmpty()) {
            val last = starts.last()
            val learned = last.plusDays(-LEAD_DAYS)
            for (year in listOf(last.year - 1, last.year)) {
                val usual = LocalDate(year, month, day)
                if (last >= usual.plusDays(-LEARN_BEFORE_DAYS) &&
                    last < usual.plusDays(WINDOW_DAYS) && learned < usual
                ) {
                    month = learned.month.ordinal + 1
                    day = learned.day
                    break
                }
            }
        }

        for (year in listOf(today.year, today.year - 1)) {
            val start = LocalDate(year, month, minOf(day, daysInMonth(year, month)))
            if (start <= today && today < start.plusDays(WINDOW_DAYS)) return start
        }
        return null
    }

    /**
     * The plants to ask about today with the start of their window: in the collection, active,
     * not dormant now, with a window today, and not gone dormant since the window started.
     * Ordered by name, case-insensitively.
     */
    fun askNow(
        plants: Iterable<PlantCareSubject>,
        periodsOf: (PlantCareSubject) -> DormantPeriods,
        hemisphere: Hemisphere,
        today: LocalDate,
        language: String = "en",
    ): List<Pair<PlantCareSubject, LocalDate>> {
        val result = mutableListOf<Pair<PlantCareSubject, LocalDate>>()
        for (plant in plants) {
            if (plant.isDeleted || !plant.inCollection || plant.isDormant) continue
            val periods = periodsOf(plant)
            val start = windowStart(plant, periods, hemisphere, today) ?: continue
            if (periods.starts.none { it >= start }) result.add(plant to start)
        }
        return result.sortedBy { it.first.displayName.sortName(language) }
    }

    private fun daysInMonth(year: Int, month: Int): Int = when (month) {
        2 -> if (isLeapYear(year)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

    private fun isLeapYear(year: Int): Boolean =
        year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
}
