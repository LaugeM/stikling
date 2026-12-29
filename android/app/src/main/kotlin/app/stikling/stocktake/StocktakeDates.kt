package app.stikling.stocktake

import app.stikling.core.settings.DateStyle
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toJavaLocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Labels.Date with Labels.resx / Labels.da.resx and the web's Styled date pattern. */
internal fun stocktakeResultDate(day: LocalDate, style: DateStyle, language: String): String {
    val danish = language.substringBefore('-').equals("da", true)
    val locale = if (danish) Locale.forLanguageTag("da-DK") else Locale.ENGLISH
    val pattern = when (style) {
        DateStyle.DayFirst -> if (danish) "d. MMM yyyy" else "d MMM yyyy"
        DateStyle.MonthFirst -> "MMM d, yyyy"
        DateStyle.YearFirst -> return day.toString()
    }
    return day.toJavaLocalDate().format(DateTimeFormatter.ofPattern(pattern, locale))
}
