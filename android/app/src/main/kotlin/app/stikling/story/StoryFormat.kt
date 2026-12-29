package app.stikling.story

import app.stikling.core.settings.DateStyle
import app.stikling.core.settings.SettingsReader
import kotlinx.serialization.json.JsonObject
import kotlinx.datetime.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Labels.Date/TextCulture.Styled: the owner's setting changes full dates, not the precision of loose dates. */
internal data class StoryDates(val language: String, val style: DateStyle) {
    companion object {
        fun fromSettings(language: String, stored: JsonObject?): StoryDates = StoryDates(language,
            SettingsReader(stored).choice("dates", DateStyle.entries) ?: DateStyle.DayFirst)
    }

    private val danish get() = language.startsWith("da")
    private val locale get() = if (danish) Locale.forLanguageTag("da-DK") else Locale.ENGLISH
    fun day(day: LocalDate): String {
        val pattern = when (style) {
            DateStyle.DayFirst -> if (danish) "d. MMM yyyy" else "d MMM yyyy"
            DateStyle.MonthFirst -> "MMM d, yyyy"
            DateStyle.YearFirst -> "yyyy-MM-dd"
        }
        return java.time.LocalDate.parse(day.toString()).format(DateTimeFormatter.ofPattern(pattern, locale))
    }

    fun loose(stored: String): String = when (stored.length) {
        4 -> stored
        7 -> java.time.YearMonth.parse(stored).format(DateTimeFormatter.ofPattern("MMMM yyyy", locale))
        else -> day(LocalDate.parse(stored))
    }
}
