package app.stikling.core.today

import app.stikling.core.care.AwayKind
import app.stikling.core.care.AwayTime
import app.stikling.core.care.plusDays
import app.stikling.core.model.VisitPattern
import kotlinx.datetime.LocalDate

/** The days a plant-sitter comes by. */
object SitterVisits {
    /**
     * The visits strictly after the day you leave and strictly before the day you are back, oldest first. Twice a
     * week alternates three and four days, so it falls on the same two weekdays.
     */
    fun dates(pattern: VisitPattern, from: LocalDate, until: LocalDate): List<LocalDate> {
        val steps = when (pattern) {
            VisitPattern.EveryDay -> listOf(1)
            VisitPattern.EveryTwoDays -> listOf(2)
            VisitPattern.EveryThreeDays -> listOf(3)
            VisitPattern.TwiceAWeek -> listOf(3, 4)
            VisitPattern.Weekly -> listOf(7)
            VisitPattern.None -> return emptyList()
        }
        val dates = mutableListOf<LocalDate>()
        var day = from
        var i = 0
        while (true) {
            day = day.plusDays(steps[i++ % steps.size])
            if (day >= until) return dates
            dates.add(day)
        }
    }

    /** The visits of the trip that is on [day]. Nothing unless someone is away, and not for quiet time. */
    fun forDay(data: TodayData, day: LocalDate): List<LocalDate> {
        val now = AwayTime.current(data.stretches, day)?.takeIf { it.kind == AwayKind.Away } ?: return emptyList()
        // The web reads the sheet only while away and fails on a pattern it doesn't know. The phone reads it on
        // every load, so an unknown pattern shows no visits rather than stopping Today.
        val pattern = data.sitterSheet.visits ?: return emptyList()
        return dates(pattern, now.trip.from, now.trip.until)
    }
}
