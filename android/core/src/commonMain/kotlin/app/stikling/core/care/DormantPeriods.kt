package app.stikling.core.care

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * The days a plant spent dormant, read off its history. A plant rests on a different pace than
 * it grows, so the watering reminder keeps the two apart.
 */
class DormantPeriods private constructor(private val periods: List<Pair<LocalDate, LocalDate?>>) {

    /** The days the periods started on, oldest first. */
    val starts: List<LocalDate> get() = periods.map { it.first }.sorted()

    /** True when the day falls in a period, counting the days it started and ended on. */
    fun contains(day: LocalDate): Boolean =
        periods.any { (start, end) -> day >= start && (end == null || day <= end) }

    companion object {
        /** The history lines that mark the start and the end of a rest. */
        const val WENT_DORMANT = "Went dormant"
        const val WOKE_UP = "Woke up from dormancy"

        val NONE = DormantPeriods(emptyList())

        /**
         * A period starts at a "Went dormant" line in the plant's history and ends at a "Woke up
         * from dormancy" line, each on the local day of its entry in [zone]. While the plant is
         * dormant now, the period it's in starts on [PlantCareSubject.dormantSince], which can
         * have been set to another day than the entry says. A period left open on a plant that
         * isn't dormant is dropped.
         */
        fun of(plant: PlantCareSubject, timeline: Iterable<TimelineEntry>, zone: TimeZone): DormantPeriods {
            val periods = mutableListOf<Pair<LocalDate, LocalDate?>>()
            var open: LocalDate? = null

            val changes = timeline
                .filter {
                    !it.isDeleted && it.kind == TimelineKind.Change &&
                        it.subjectType == SubjectType.Plant && it.subjectId == plant.id
                }
                .sortedBy { it.occurredAt }

            for (entry in changes) {
                val day = entry.occurredAt.toLocalDateTime(zone).date
                for (line in (entry.text ?: "").split('\n').map { it.trim() }) {
                    if (line == WENT_DORMANT) {
                        if (open == null) open = day
                    } else if (line == WOKE_UP) {
                        val start = open
                        if (start != null) {
                            periods.add(start to day)
                            open = null
                        }
                    }
                }
            }

            val since = plant.dormantSince
            if (since != null) periods.add(since to null)

            return DormantPeriods(periods)
        }
    }
}
