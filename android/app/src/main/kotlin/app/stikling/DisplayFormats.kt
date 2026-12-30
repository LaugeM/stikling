package app.stikling

import app.stikling.core.settings.ClockStyle
import app.stikling.core.settings.DateStyle
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Like TextCulture.Styled on the web. Keep partial dates partial and preserve the weekday. */
internal class DisplayFormats(
    val dates: DateStyle = DateStyle.DayFirst,
    val clock: ClockStyle = ClockStyle.TwentyFourHour,
) {
    fun styled(pattern: String): String {
        if (dates == DateStyle.DayFirst || 'd' !in pattern) return pattern
        val month = Regex("M+").find(pattern)?.value ?: return pattern
        val weekday = Regex("E+").find(pattern)?.value
        val year = 'y' in pattern
        if (dates == DateStyle.MonthFirst) {
            return (weekday?.let { "$it, " } ?: "") + "$month d" + if (year) ", yyyy" else ""
        }
        if (month.length == 4 && !year) return pattern
        return (weekday?.let { "$it " } ?: "") + if (year) "yyyy-MM-dd" else "MM-dd"
    }

    fun date(pattern: String, locale: Locale): DateTimeFormatter = DateTimeFormatter.ofPattern(styled(pattern), locale)

    fun fullDate(locale: Locale, long: Boolean = false): DateTimeFormatter =
        date(fullPattern(locale, long), locale)

    private fun fullPattern(locale: Locale, long: Boolean) =
        (if (locale.language == "da") "d. " else "d ") + if (long) "MMMM yyyy" else "MMM yyyy"

    val timePattern get() = if (clock == ClockStyle.TwelveHour) "h:mm a" else "HH:mm"

    val time by lazy { DateTimeFormatter.ofPattern(timePattern, Locale.US) }

    fun dateTime(locale: Locale): DateTimeFormatter =
        DateTimeFormatter.ofPattern(styled(fullPattern(locale, false)) + " " + timePattern, locale)
}

// Formatters are also built off the UI thread, for example when preparing Today and the widget.
@Volatile internal var displayFormats = DisplayFormats()
    private set

internal fun Look.applyFormats() {
    displayFormats = DisplayFormats(dates, clock)
}
