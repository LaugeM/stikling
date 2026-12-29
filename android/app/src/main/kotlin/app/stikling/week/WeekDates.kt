package app.stikling.week

import app.stikling.core.settings.DateStyle
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toJavaLocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class WeekDateKind { LongDay, ShortDay, DayYear, MonthYear }

/** The caller supplies the localized resource pattern; keep a partial flowering date partial. */
internal fun weekDate(day: LocalDate, kind: WeekDateKind, style: DateStyle,
    dayFirstPattern: String, language: String): String {
    val locale = if (language.substringBefore('-').equals("da", true)) Locale.forLanguageTag("da-DK") else Locale.ENGLISH
    // These are the four resource patterns this screen passes to the web's TextCulture.Styled.
    val pattern = when (style) {
        DateStyle.DayFirst -> dayFirstPattern
        DateStyle.MonthFirst -> when (kind) {
            WeekDateKind.LongDay -> "EEEE, MMMM d"
            WeekDateKind.ShortDay -> "MMM d"
            WeekDateKind.DayYear -> "MMM d, yyyy"
            WeekDateKind.MonthYear -> dayFirstPattern
        }
        DateStyle.YearFirst -> when (kind) {
            WeekDateKind.ShortDay -> "MM-dd"
            WeekDateKind.DayYear -> return day.toString()
            WeekDateKind.LongDay, WeekDateKind.MonthYear -> dayFirstPattern
        }
    }
    return day.toJavaLocalDate().format(DateTimeFormatter.ofPattern(pattern, locale))
}
