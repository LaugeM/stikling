package app.stikling

import app.stikling.core.settings.ClockStyle
import app.stikling.core.settings.DateStyle
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayFormatsTest {
    @Test
    fun timeLabelsDoNotRoundToTheReminderMenusQuarterHours() {
        val afternoon = LocalTime.of(13, 5)
        assertEquals("13:05", DisplayFormats().time.format(afternoon))
        assertEquals("1:05 PM", DisplayFormats(clock = ClockStyle.TwelveHour).time.format(afternoon))
    }

    @Test
    fun keepsPartialDatesAndWeekdays() {
        val us = DisplayFormats(DateStyle.MonthFirst, ClockStyle.TwelveHour)
        val iso = DisplayFormats(DateStyle.YearFirst)
        val day = LocalDateTime.of(2026, 12, 30, 14, 5)
        assertEquals("Dec 30, 2026 2:05 PM", us.dateTime(Locale.ENGLISH).format(day))
        assertEquals("2026-12-30 14:05", iso.dateTime(Locale.ENGLISH).format(day))
        assertEquals("EEEE, MMMM d", us.styled("EEEE d. MMMM"))
        assertEquals("EEE MM-dd", iso.styled("EEE d MMM"))
        assertEquals("MMMM yyyy", us.styled("MMMM yyyy"))
        assertEquals("d. MMMM", iso.styled("d. MMMM"))
    }
}
