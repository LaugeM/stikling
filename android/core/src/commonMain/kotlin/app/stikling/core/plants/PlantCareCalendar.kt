package app.stikling.core.plants

import app.stikling.core.care.CareKind
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.plus

enum class CareDayMark { None, Reading, Watered, Fed }
data class CareCalendarDay(val date: LocalDate, val mark: CareDayMark, val future: Boolean)
data class CareCalendarMonth(val start: LocalDate, val days: List<CareCalendarDay>)
data class PlantCareCalendar(
    val months: List<CareCalendarMonth>, val waterings: Int, val feeds: Int, val readings: Int,
)

/** CareCalendar.Build: the plant diary already contains only this plant's live rows in this collection.
 * Count entries (a watering with feed counts in both totals), but draw only the strongest mark each day.
 * A future mark in this month stays in its detail list, as on the web, not in the totals or visible grid. */
fun careCalendar(diary: List<DiaryDay>, today: LocalDate): PlantCareCalendar? {
    val current = LocalDate(today.year, today.month, 1)
    val firstShown = current.minus(11, DateTimeUnit.MONTH)
    val nextMonth = current.plus(1, DateTimeUnit.MONTH)
    val marks = mutableMapOf<LocalDate, CareDayMark>()
    var first: LocalDate? = null
    var watered = 0
    var fed = 0
    var readings = 0
    for (group in diary) {
        val date = group.day
        if (date < firstShown || date >= nextMonth) continue
        for (entry in group.entries) {
            if (entry !is DiaryCare) continue
            val isWater = entry.kind == CareKind.Watered || entry.kind == CareKind.ToppedUp
            val mark = when {
                entry.kind == CareKind.Fertilised || (isWater && entry.withFeed) -> CareDayMark.Fed
                isWater -> CareDayMark.Watered
                entry.kind == CareKind.MoistureReading -> CareDayMark.Reading
                else -> continue
            }
            if (mark > (marks[date] ?: CareDayMark.None)) marks[date] = mark
            if (date > today) continue
            if (first == null || date < first) first = date
            if (isWater) watered++
            if (mark == CareDayMark.Fed) fed++
            if (mark == CareDayMark.Reading) readings++
        }
    }
    val oldest = first ?: return null
    val months = buildList {
        var month = current
        val stop = LocalDate(oldest.year, oldest.month, 1)
        while (month >= stop) {
            val length = month.daysUntil(month.plus(1, DateTimeUnit.MONTH))
            val days = (1..length).map { day ->
                val date = LocalDate(month.year, month.month, day)
                CareCalendarDay(date, marks[date] ?: CareDayMark.None, date > today)
            }
            add(CareCalendarMonth(month, days))
            month = month.minus(1, DateTimeUnit.MONTH)
        }
    }
    return PlantCareCalendar(months, watered, fed, readings)
}
