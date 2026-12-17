package app.stikling.core.care

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow

/**
 * When a plant is next worth a look for watering, learned only from its own care log. It never
 * uses a care guide or a fixed interval, says nothing until there is enough to go on, and when
 * in doubt it guesses later. A reminder to water too early does more harm than a late one, so
 * the day is the day to check the plant, not the day to water it.
 */
data class WateringGuess(
    val form: WateringForm,
    val mode: WateringMode,
    val lastWatered: LocalDate?,
    val daysSince: Int?,
    val usualDays: Int?,
    val learnedFrom: Int,
    val wateringsNeeded: Int,
    val checkOn: LocalDate?,
    val latestReading: MoistureReading?,
    val seasonAdjusted: Boolean,
    val daysShortening: Boolean,
) {
    companion object {
        /** Gaps between waterings needed before the interval is trusted. */
        const val GAPS_NEEDED = 3

        /** The most days ahead a falling trend is trusted to say when the meter reaches the level. */
        const val MAX_TREND_DAYS = 365

        // Every older sample counts this much less than the one after it
        private const val RECENCY_DECAY = 0.8

        // Samples from an earlier year count extra when it's the same time of year now
        private const val LAST_YEAR_WEIGHT = 1.5

        /**
         * How many days to wait before asking again when the meter still reads wet, a fraction of
         * the usual time it takes to dry down. For the "Still wet" answer on Today.
         */
        fun stillWetWait(usualDays: Int): Int =
            maxOf(1, roundHalfAwayFromZero(usualDays / 4.0).toInt())

        // Anything that puts water in counts, the way topping up and flushing a reservoir does
        private fun putsWaterIn(kind: CareKind): Boolean =
            kind == CareKind.Watered || kind == CareKind.Fertilised ||
                kind == CareKind.Flushed || kind == CareKind.ToppedUp

        private fun ownLogs(plant: PlantCareSubject, logs: Iterable<CareLog>): List<CareLog> =
            logs.filter {
                !it.isDeleted && it.plantId == plant.id &&
                    (plant.wateringSince == null || it.occurredOn >= plant.wateringSince)
            }

        /** The days the plant got water, oldest first, once each however many entries a day has. */
        fun waterings(plant: PlantCareSubject, logs: Iterable<CareLog>): List<LocalDate> =
            ownLogs(plant, logs)
                .filter { putsWaterIn(it.kind) }
                .map { it.occurredOn }
                .distinct()
                .sorted()

        /**
         * The days between each watering and the next, with the day each started on, oldest first.
         * Nothing is left out but the gaps across a stretch away or a stretch not logged, so it
         * holds the dormant stretches too.
         */
        fun gaps(
            plant: PlantCareSubject,
            logs: Iterable<CareLog>,
            stretches: List<AwayStretch>,
        ): List<Pair<LocalDate, Int>> = gapsBetween(plant, waterings(plant, logs), stretches)

        /** The gaps that started while the plant was dormant, or the ones that didn't. */
        fun gaps(
            plant: PlantCareSubject,
            logs: Iterable<CareLog>,
            periods: DormantPeriods,
            dormant: Boolean,
            stretches: List<AwayStretch>,
        ): List<Pair<LocalDate, Int>> =
            gaps(plant, logs, stretches).filter { periods.contains(it.first) == dormant }

        // A gap across a stretch the plant wasn't watered in says nothing about its pace, see
        // AwayTime.leavesOut. Nor does one across a stretch that wasn't logged, even with a
        // watering logged inside it.
        private fun gapsBetween(
            plant: PlantCareSubject,
            days: List<LocalDate>,
            stretches: List<AwayStretch>,
        ): List<Pair<LocalDate, Int>> {
            val gaps = mutableListOf<Pair<LocalDate, Int>>()
            for (i in 0 until (days.size - 1)) {
                if (!AwayTime.leavesOut(stretches, days, days[i], days[i + 1]) &&
                    !NotLoggedStretch.anyCrosses(plant, days[i], days[i + 1])
                ) {
                    gaps.add(days[i] to days[i].daysUntil(days[i + 1]))
                }
            }
            return gaps
        }

        /**
         * Works out the guess for one plant.
         *
         * [logs] are care entries for any plants; only this plant's count.
         * [timeline] entries for any subject; only this plant's changes count, for telling when
         * it was dormant. [lit] means the plant is under a grow light, so the time of year says
         * nothing about it. [seasonFactor] is how much the collection's plants shift their pace
         * this month, from [WateringSeasonFactor]. [stretches] are the stretches set aside; a gap
         * or a dry-down across one the plant wasn't watered in is left out.
         */
        fun of(
            plant: PlantCareSubject,
            logs: Iterable<CareLog>,
            timeline: Iterable<TimelineEntry>,
            form: WateringForm,
            lit: Boolean,
            hemisphere: Hemisphere,
            today: LocalDate,
            seasonFactor: Double?,
            stretches: List<AwayStretch>,
            zone: TimeZone,
        ): WateringGuess {
            val own = ownLogs(plant, logs)
            val waterings = own.filter { putsWaterIn(it.kind) }.map { it.occurredOn }.distinct().sorted()
            val periods = DormantPeriods.of(plant, timeline, zone)
            val dormant = plant.isDormant
            val shortening = !lit && Seasons.daysShortening(today, hemisphere)

            val last = waterings.lastOrNull()
            val daysSince = last?.let { maxOf(0, it.daysUntil(today)) }

            // One reading a day, the one written last
            val readings = own
                .filter { it.kind == CareKind.MoistureReading && it.moisture != null }
                .groupBy { it.occurredOn }
                .map { (on, group) -> on to group.sortedBy { it.createdAt }.last().moisture!! }
                .sortedBy { it.first }

            val latest = if (last != null && readings.any { it.first > last }) {
                val newest = readings.last()
                MoistureReading(newest.second, newest.first, maxOf(0, newest.first.daysUntil(today)))
            } else {
                null
            }

            fun make(
                mode: WateringMode,
                usual: Int?,
                learnedFrom: Int,
                needed: Int,
                checkOn: LocalDate?,
                adjusted: Boolean,
            ) = WateringGuess(form, mode, last, daysSince, usual, learnedFrom, needed, checkOn, latest, adjusted, shortening)

            // Only what happened in the same state counts: a plant resting waters on another pace
            val inBucket = waterings.filter { periods.contains(it) == dormant }

            // The meter, for a plant that dries out between waterings
            if (form == WateringForm.TopWatered && waterings.size >= 2) {
                val waterAt = plant.waterAt ?: PlantCareSubject.DEFAULT_WATER_AT
                val dry = dryDowns(plant, waterings, readings, periods, dormant, waterAt, stretches)
                if (dry.isNotEmpty()) {
                    val (dryDays, adjusted) = estimate(dry, today, lit, hemisphere, seasonFactor)
                    val lastDay = waterings.last()
                    val checkOn = meterCheckOn(
                        lastDay,
                        readings.filter { it.first > lastDay },
                        dryDays,
                        waterAt,
                    )
                    return make(WateringMode.Meter, dryDays, dry.size, 0, checkOn, adjusted)
                }
            }

            val gaps = gapsBetween(plant, waterings, stretches)
                .filter { periods.contains(it.first) == dormant }
            if (gaps.size >= GAPS_NEEDED && last != null) {
                val (days, adjusted) = estimate(gaps, today, lit, hemisphere, seasonFactor)
                return make(WateringMode.Interval, days, gaps.size + 1, 0, last.plusDays(days), adjusted)
            }

            return make(
                WateringMode.Learning,
                null,
                inBucket.size,
                maxOf(1, GAPS_NEEDED + 1 - inBucket.size),
                null,
                false,
            )
        }

        // For each cycle that began in the right state: the days from the watering until the meter
        // first read the watering level or lower. A reading on the day of the next watering belongs
        // to the cycle that ends then. A cycle that crosses a stretch not logged is left out whole.
        private fun dryDowns(
            plant: PlantCareSubject,
            waterings: List<LocalDate>,
            readings: List<Pair<LocalDate, Int>>,
            periods: DormantPeriods,
            dormant: Boolean,
            waterAt: Int,
            stretches: List<AwayStretch>,
        ): List<Pair<LocalDate, Int>> {
            val samples = mutableListOf<Pair<LocalDate, Int>>()
            for (i in 0 until (waterings.size - 1)) {
                val start = waterings[i]
                val next = waterings[i + 1]
                if (periods.contains(start) != dormant ||
                    NotLoggedStretch.anyCrosses(plant, start, next)
                ) {
                    continue
                }

                val dry = readings.firstOrNull { it.first > start && it.first <= next && it.second <= waterAt }
                if (dry != null && !AwayTime.leavesOut(stretches, waterings, start, dry.first)) {
                    samples.add(start to start.daysUntil(dry.first))
                }
            }
            return samples
        }

        private fun meterCheckOn(
            last: LocalDate,
            cycle: List<Pair<LocalDate, Int>>,
            dryDays: Int,
            waterAt: Int,
        ): LocalDate {
            if (cycle.isEmpty()) return last.plusDays(dryDays)

            val (on, value) = cycle.last()

            // The meter already says dry
            if (value <= waterAt) return on

            // Falling over several readings: when the line through them reaches the watering level
            if (cycle.size >= 2) {
                val slope = slope(cycle)
                if (slope != null) {
                    val byTrend = byTrend(on, value, waterAt, slope)
                    if (byTrend != null) return byTrend
                }
            }

            // Still wet and no trend to go by: the usual time to dry, and not before a while from now
            val usual = last.plusDays(dryDays)
            val later = on.plusDays(stillWetWait(dryDays))
            return if (usual > later) usual else later
        }

        /**
         * The day a line falling by [slope] points a day from [value] on [on] reaches the watering
         * level, and never before the day after. Null when it isn't falling, or so slowly it would
         * take more than [MAX_TREND_DAYS]: a slope that is almost flat, or only off zero by
         * rounding, says nothing about when it will be dry.
         */
        fun byTrend(on: LocalDate, value: Int, waterAt: Int, slope: Double): LocalDate? {
            if (!(slope < 0) || slope.isNaN()) return null
            val daysToGo = ceil((value - waterAt) / -slope)
            if (daysToGo.isNaN() || daysToGo > MAX_TREND_DAYS) return null
            return on.plusDays(maxOf(1, daysToGo.toInt()))
        }

        // Reading points per day, by least squares. Null with only one day to go by.
        private fun slope(points: List<Pair<LocalDate, Int>>): Double? {
            val meanX = points.map { it.first.toEpochDays().toDouble() }.average()
            val meanY = points.map { it.second.toDouble() }.average()
            val spread = points.sumOf {
                val x = it.first.toEpochDays().toDouble() - meanX
                x * x
            }
            if (spread == 0.0) return null
            return points.sumOf {
                (it.first.toEpochDays().toDouble() - meanX) * (it.second - meanY)
            } / spread
        }

        /**
         * The usual number of days from samples of (the day it started, how many days it took).
         * Recent samples count most. When it isn't under a light, the time of year matters too:
         * the same weeks of earlier years lead when there are enough, otherwise other plants'
         * shift this month moves the plant's own median, and while the days shorten the guess
         * leans to the slower end. The result is at least a day.
         */
        internal fun estimate(
            samples: List<Pair<LocalDate, Int>>,
            today: LocalDate,
            lit: Boolean,
            hemisphere: Hemisphere,
            seasonFactor: Double?,
        ): Pair<Int, Boolean> {
            val ordered = samples.sortedBy { it.first }
            var recent = ordered.filter { it.first.daysUntil(today) <= 365 }
            if (recent.isEmpty()) recent = ordered

            val median = whole(percentile(weigh(recent), 0.5))
            if (lit) return median to false

            val shortening = Seasons.daysShortening(today, hemisphere)
            val lastYears = ordered.filter {
                it.first.daysUntil(today) > 300 && Seasons.sameTimeOfYear(it.first, today)
            }

            val value = when {
                lastYears.size >= 2 ->
                    // Last year can make it later than the recent pace but never earlier, so a
                    // quick spring last year doesn't bring a check forward
                    maxOf(percentile(weigh(lastYears, LAST_YEAR_WEIGHT), 0.5), median.toDouble())
                seasonFactor != null -> {
                    // Other plants can only make it later than this plant's own recent pace, never
                    // earlier. In spring its own gaps get shorter by themselves.
                    val own = ordered.map { it.second }.sorted()[ordered.size / 2] * seasonFactor
                    maxOf(own, median.toDouble())
                }
                shortening -> percentile(weigh(recent), 0.75)
                else -> median.toDouble()
            }

            val days = whole(value)
            return days to (days != median)
        }

        private fun whole(days: Double): Int = maxOf(1, roundHalfAwayFromZero(days).toInt())

        // Math.Round with MidpointRounding.AwayFromZero: an exact half rounds away from zero
        private fun roundHalfAwayFromZero(value: Double): Long {
            val lower = floor(value)
            val fraction = value - lower
            return when {
                fraction < 0.5 -> lower.toLong()
                fraction > 0.5 -> lower.toLong() + 1
                else -> if (value >= 0) lower.toLong() + 1 else lower.toLong()
            }
        }

        // Newest first gets 1, and each one before it a bit less
        private fun weigh(
            byStart: List<Pair<LocalDate, Int>>,
            extra: Double = 1.0,
        ): List<Pair<Int, Double>> =
            byStart.mapIndexed { index, sample ->
                sample.second to extra * RECENCY_DECAY.pow(byStart.size - 1 - index)
            }

        // Where the weights add up to the share. On a tie it takes the later one, which leans late.
        internal fun percentile(weighted: List<Pair<Int, Double>>, share: Double): Double {
            val sorted = weighted.sortedBy { it.first }
            val goal = sorted.sumOf { it.second } * share + 1e-9
            var sum = 0.0
            for ((days, weight) in sorted) {
                sum += weight
                if (sum > goal) return days.toDouble()
            }
            return sorted.last().first.toDouble()
        }
    }
}
