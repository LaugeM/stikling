package app.stikling.core.care

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** A range of days. Low and high are the same when the gaps hardly differ. */
data class DayRange(val low: Int, val high: Int)

/**
 * How long a plant has gone between waterings in the brighter and in the darker half of the year,
 * from its own log. It only states what happened, and the watering reminder doesn't use it.
 */
data class WateringSeasons(val brighter: DayRange, val darker: DayRange) {
    companion object {
        /**
         * The ranges, or null unless each half has at least [WateringGuess.GAPS_NEEDED] gaps.
         * Also null under a grow light, where the time of year says nothing about the plant. A gap
         * counts for the half it started in. One that touches a rest is left out, since a plant
         * resting waters on another pace, and so is one across a stretch away. Each range is the
         * middle half of the gaps, so one forgotten watering doesn't stretch it.
         */
        fun of(
            plant: PlantCareSubject,
            logs: Iterable<CareLog>,
            timeline: Iterable<TimelineEntry>,
            lit: Boolean,
            hemisphere: Hemisphere,
            stretches: List<AwayStretch>,
            zone: TimeZone,
        ): WateringSeasons? {
            if (lit) return null

            val periods = DormantPeriods.of(plant, timeline, zone)
            val gaps = WateringGuess.gaps(plant, logs, stretches)
                .filter { !touchesRest(it.first, it.second, periods) }
            val byHalf = gaps.groupBy { Seasons.inBrighterHalf(it.first, hemisphere) }

            val brighter = rangeOf(byHalf[true] ?: emptyList())
            val darker = rangeOf(byHalf[false] ?: emptyList())
            return if (brighter != null && darker != null) {
                WateringSeasons(brighter, darker)
            } else {
                null
            }
        }

        // Started during a rest, or a rest began before the next watering
        private fun touchesRest(start: LocalDate, days: Int, periods: DormantPeriods): Boolean =
            periods.contains(start) || periods.starts.any { it > start && it < start.plusDays(days) }

        private fun rangeOf(gaps: List<Pair<LocalDate, Int>>): DayRange? {
            val weighted = gaps.map { it.second to 1.0 }
            return if (weighted.size < WateringGuess.GAPS_NEEDED) {
                null
            } else {
                DayRange(
                    WateringGuess.percentile(weighted, 0.25).toInt(),
                    WateringGuess.percentile(weighted, 0.75).toInt(),
                )
            }
        }
    }
}
