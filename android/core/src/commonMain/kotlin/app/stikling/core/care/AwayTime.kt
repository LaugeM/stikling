package app.stikling.core.care

import kotlinx.datetime.LocalDate

/** Stretches that overlap or touch, taken as one. */
data class AwaySpan(
    val from: LocalDate,
    val until: LocalDate,
    val kind: AwayKind,
    val stretches: List<AwayStretch>,
) {
    /** True on the days from [from] up to, but not including, [until]. */
    fun isOn(day: LocalDate): Boolean = from <= day && day < until

    /**
     * The days actually away: from the first Away stretch's start to the last one's end, without
     * quiet time that touches the trip. The span itself when there is no Away stretch in it.
     */
    val trip: AwaySpan
        get() {
            val away = stretches.filter { it.kind == AwayKind.Away }
            return if (away.isEmpty()) {
                this
            } else {
                AwaySpan(away.minOf { it.from }, away.maxOf { it.until }, AwayKind.Away, away)
            }
        }
}

/** Working out where today is among the stretches that have been set aside. */
object AwayTime {
    /** How many days the list on the day back shows: the day itself and the two after. */
    const val BACK_DAYS = 3

    /** How many days ahead an Away stretch is mentioned on Today. */
    const val UPCOMING_DAYS = 7

    /**
     * The stretches as spans, oldest first. Ones that overlap are one span, and so are ones of the
     * same kind that touch. Deleted ones are ignored.
     */
    fun spans(stretches: Iterable<AwayStretch>): List<AwaySpan> {
        val spans = mutableListOf<AwaySpan>()
        var group = mutableListOf<AwayStretch>()
        var until: LocalDate? = null

        for (stretch in stretches
            .filter { !it.isDeleted && it.until > it.from }
            .sortedWith(compareBy({ it.from }, { it.until }))
        ) {
            if (group.isNotEmpty()) {
                val end = until!!
                // Touching only joins two stretches of the same kind: quiet time right after a
                // trip is its own span
                val touchesOtherKind =
                    stretch.from == end && group.none { it.until == end && it.kind == stretch.kind }
                if (stretch.from > end || touchesOtherKind) {
                    spans.add(close(group, end))
                    group = mutableListOf()
                }
            }
            until = if (group.isEmpty() || stretch.until > until!!) stretch.until else until
            group.add(stretch)
        }

        if (group.isNotEmpty()) spans.add(close(group, until!!))
        return spans
    }

    private fun close(group: List<AwayStretch>, until: LocalDate): AwaySpan =
        AwaySpan(
            group[0].from,
            until,
            if (group.any { it.kind == AwayKind.Away }) AwayKind.Away else AwayKind.Quiet,
            group.toList(),
        )

    /** The span that is on today, or null. */
    fun current(stretches: Iterable<AwayStretch>, today: LocalDate): AwaySpan? =
        spans(stretches).firstOrNull { it.isOn(today) }

    /** True when a stretch is on that day. */
    fun isOn(stretches: Iterable<AwayStretch>, day: LocalDate): Boolean =
        current(stretches, day) != null

    /** The next Away span that starts within the coming week. A quiet one never counts. */
    fun upcoming(stretches: Iterable<AwayStretch>, today: LocalDate): AwaySpan? =
        spans(stretches).firstOrNull {
            it.kind == AwayKind.Away && it.from > today && it.from <= today.plusDays(UPCOMING_DAYS)
        }

    /**
     * The day back of the latest span that has ended within the last [BACK_DAYS] days, counting
     * the day back itself. Null when there is none, or when another span is on today.
     */
    fun backDay(stretches: Iterable<AwayStretch>, today: LocalDate): LocalDate? {
        val spans = spans(stretches)
        if (spans.any { it.from <= today && today < it.until }) return null
        return spans
            .filter { it.until <= today && today < it.until.plusDays(BACK_DAYS) }
            .lastOrNull()
            ?.until
    }

    /**
     * Whether a gap between two days, or the wait for a meter to read dry, is left out of what the
     * watering reminder learns. It is when it overlaps a stretch the plant wasn't watered in: a
     * watering inside the stretch, e.g. by a plant-sitter, means it was looked after, so the gap
     * counts. Touching a stretch doesn't overlap it.
     */
    fun leavesOut(
        stretches: Iterable<AwayStretch>,
        waterings: List<LocalDate>,
        a: LocalDate,
        b: LocalDate,
    ): Boolean =
        stretches.any { stretch ->
            !stretch.isDeleted && a < stretch.until && b > stretch.from &&
                waterings.none { day -> stretch.from < day && day < stretch.until }
        }
}
