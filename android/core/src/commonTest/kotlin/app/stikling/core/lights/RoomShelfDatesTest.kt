package app.stikling.core.lights

import app.stikling.core.settings.ClockStyle
import app.stikling.core.settings.DateStyle
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlin.test.*

class RoomShelfDatesTest {
    private val date=LocalDate(2024,9,11)
    private val at=LocalTime(14,35,52)
    @Test fun englishAndDanishReadingsAndShelfDatesMatchWebDatePatterns() {
        val en=RoomShelfDates(false)
        val da=RoomShelfDates(true)
        assertEquals("11 Sep 2024",en.day(date))
        assertEquals("11. sep. 2024",da.day(date))
        assertEquals("11 Sep 2024 · 14:35",en.reading(date,at))
        assertEquals("11. sep. 2024 · 14:35",da.reading(date,at))
        assertEquals("11. sep. 2024",da.reading(date,null))
        assertEquals("2024-09-11",date.toString())
        assertEquals("14:35:52",at.toString())
    }

    @Test fun bothLanguagesFollowStoredDateAndClockPreferences() {
        assertEquals("Sep 11, 2024 · 2:35 PM",RoomShelfDates(false,DateStyle.MonthFirst,ClockStyle.TwelveHour).reading(date,at))
        assertEquals("sep. 11, 2024 · 2:35 PM",RoomShelfDates(true,DateStyle.MonthFirst,ClockStyle.TwelveHour).reading(date,at))
        assertEquals("2024-09-11 · 12:05 AM",RoomShelfDates(true,DateStyle.YearFirst,ClockStyle.TwelveHour).reading(date,LocalTime(0,5)))
        assertEquals("12:00 PM",RoomShelfDates(false,clock=ClockStyle.TwelveHour).time(LocalTime(12,0)))
    }
}
