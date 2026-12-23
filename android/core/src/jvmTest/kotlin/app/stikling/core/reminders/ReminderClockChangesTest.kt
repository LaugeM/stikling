package app.stikling.core.reminders

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone

class ReminderClockChangesTest {
    @Test
    fun aRepeatedQuarterHourInATwoHourOverlapIsDueOnlyAtTheStandardTime() {
        val zone = TimeZone.of("Antarctica/Troll")
        val day = LocalDate(2026, 10, 25)
        val time = LocalTime(1, 15)
        val previous = LocalDate(2026, 10, 24)
        val first = Instant.parse("2026-10-24T23:15:00Z")
        val second = Instant.parse("2026-10-25T01:15:00Z")
        assertEquals(second, DailyReminder.at(day, time, zone))
        assertNull(DailyReminder.dueDay(first, zone, time, previous))
        assertEquals(second, DailyReminder.nextAt(first, zone, time, previous))
        assertEquals(day, DailyReminder.dueDay(second, zone, time, previous))
    }

    @Test
    fun aMissingQuarterHourOnLordHoweMovesOneWallClockHourAsOnTheServer() {
        // The clocks go from 02:00 to 02:30. NotificationRules.At shifts invalid times by one hour.
        val zone = TimeZone.of("Australia/Lord_Howe")
        val day = LocalDate(2026, 10, 4)
        val time = LocalTime(2, 15)
        assertEquals(Instant.parse("2026-10-03T16:15:00Z"), DailyReminder.at(day, time, zone))
        assertNull(DailyReminder.dueDay(Instant.parse("2026-10-03T15:45:00Z"), zone, time, null))
        assertEquals(day, DailyReminder.dueDay(Instant.parse("2026-10-03T16:15:00Z"), zone, time, null))
    }
}
