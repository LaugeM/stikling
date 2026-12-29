package app.stikling.core.lights

import app.stikling.core.settings.ClockStyle
import app.stikling.core.settings.DateStyle
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.number

/** Labels.Date and TextCulture.TimeOf use invariant English (not the device's locale) and Danish culture.
 * These are display values only; local dates, form fields and persisted ISO values are not changed. */
data class RoomShelfDates(
    val danish: Boolean,
    val style: DateStyle = DateStyle.DayFirst,
    val clock: ClockStyle = ClockStyle.TwentyFourHour,
) {
    fun day(date: LocalDate): String {
        val month = (if (danish) DA else EN)[date.month.number - 1]
        val year = date.year.toString().padStart(4,'0')
        return when(style) {
            DateStyle.DayFirst -> "${date.day}${if (danish) ". " else " "}$month $year"
            DateStyle.MonthFirst -> "$month ${date.day}, $year"
            DateStyle.YearFirst -> date.toString()
        }
    }

    fun time(value: LocalTime): String {
        val minutes = value.minute.toString().padStart(2,'0')
        return when (clock) {
            ClockStyle.TwentyFourHour -> "${value.hour.toString().padStart(2,'0')}:$minutes"
            ClockStyle.TwelveHour -> "${(value.hour % 12).takeIf { it != 0 } ?: 12}:$minutes ${if (value.hour < 12) "AM" else "PM"}"
        }
    }

    fun reading(date: LocalDate, at: LocalTime?) = listOfNotNull(day(date),at?.let(::time)).joinToString(" · ")

    private companion object {
        // Culture month abbreviations of da-DK and invariant CultureInfo, as used in TextCulture.ForDates.
        val DA = listOf("jan.","feb.","mar.","apr.","maj","jun.","jul.","aug.","sep.","okt.","nov.","dec.")
        val EN = listOf("Jan","Feb","Mar","Apr","May","Jun","Jul","Aug","Sep","Oct","Nov","Dec")
    }
}
