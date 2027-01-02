package app.stikling.core.calendar

import app.stikling.core.care.plusDays
import app.stikling.core.today.TodayData
import app.stikling.core.today.TodayNotice
import app.stikling.core.today.TodaySections
import app.stikling.core.today.day
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable

@Serializable
data class CalendarDay(val day: LocalDate, val title: String, val description: String)

/** CalendarFeed.Days. Each date uses the same uncapped, ordered parts as the notification. */
object CalendarFeed {
    val parts = listOf("round", "soil", "care", "pests", "plants", "propagations", "photos")
    const val TODAY_URL = "https://stikling.app/"

    fun days(
        data: TodayData, now: Instant, zone: TimeZone, language: String,
        leaveOut: Set<String> = emptySet(), todayUrl: String = TODAY_URL, days: Int = TodayNotice.DAYS_AHEAD,
    ): List<CalendarDay> {
        val today = now.day(zone)
        val factors = mutableMapOf<Int, Double?>()
        return (0 until days).mapNotNull { offset ->
            val day = today.plusDays(offset)
            val sections = TodaySections.forDay(data, day, zone, now, language, factors)
            val lines = TodayNotice.parts(sections, leaveOut)
            val title = TodayNotice.join(lines, language) ?: return@mapNotNull null
            CalendarDay(day, fit("Stikling: $title", 200), fit(describe(lines, todayUrl, language), 2000))
        }
    }

    /** Calendar.resx and Calendar.da.resx. Only the title uses the notification's four-part cap. */
    internal fun describe(parts: List<String>, todayUrl: String, language: String): String {
        val extra = parts.size - 20
        val lines = if (extra <= 0) parts else parts.take(20) +
            if (language == "da") "og $extra til" else "and $extra more"
        val open = if (language == "da") "Åbn \"I dag\": " else "Open Today: "
        return lines.joinToString("\n") + "\n\n" + open + todayUrl
    }

    /** The server's limits, like C# string.Length, count UTF-16 code units. */
    internal fun fit(text: String, limit: Int): String {
        if (text.length <= limit) return text
        var end = limit - 1
        if (text[end].isLowSurrogate()) end--
        return text.take(end) + "…"
    }
}
