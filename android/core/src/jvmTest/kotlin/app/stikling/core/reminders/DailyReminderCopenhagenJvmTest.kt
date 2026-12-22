package app.stikling.core.reminders

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone

/** The time of day across the clock changes in Denmark, as the server's NotificationRules.At takes it. */
class DailyReminderCopenhagenJvmTest {
    private val zone = TimeZone.of("Europe/Copenhagen")
    private val eight = LocalTime(8, 0)

    @Test
    fun theSameLocalTimeEitherSideOfTheChange() {
        // Summer time starts on 28 March 2027 and ends on 25 October 2026
        assertEquals(Instant.parse("2027-03-27T07:00:00Z"), DailyReminder.at(LocalDate(2027, 3, 27), eight, zone))
        assertEquals(Instant.parse("2027-03-28T06:00:00Z"), DailyReminder.at(LocalDate(2027, 3, 28), eight, zone))
        assertEquals(Instant.parse("2026-10-24T06:00:00Z"), DailyReminder.at(LocalDate(2026, 10, 24), eight, zone))
        assertEquals(Instant.parse("2026-10-25T07:00:00Z"), DailyReminder.at(LocalDate(2026, 10, 25), eight, zone))
    }

    @Test
    fun aTimeInTheSpringGapMovesOnAnHour() {
        // 02:30 doesn't exist on 28 March 2027: it is 03:30 summer time
        assertEquals(Instant.parse("2027-03-28T01:30:00Z"), DailyReminder.at(LocalDate(2027, 3, 28), LocalTime(2, 30), zone))
        assertEquals(Instant.parse("2027-03-28T01:00:00Z"), DailyReminder.at(LocalDate(2027, 3, 28), LocalTime(2, 0), zone))
    }

    @Test
    fun aTimeThatComesTwiceInTheAutumnIsTheSecond() {
        // 02:30 comes at 00:30Z in summer time and 01:30Z in standard time
        assertEquals(Instant.parse("2026-10-25T01:30:00Z"), DailyReminder.at(LocalDate(2026, 10, 25), LocalTime(2, 30), zone))
    }

    @Test
    fun aTimeThatComesTwiceInAHalfHourChangeIsTheSecond() {
        // Lord Howe Island goes back half an hour on 4 April 2027: 01:45 comes at 14:45Z and 15:15Z
        val zone = TimeZone.of("Australia/Lord_Howe")
        assertEquals(Instant.parse("2027-04-03T15:15:00Z"), DailyReminder.at(LocalDate(2027, 4, 4), LocalTime(1, 45), zone))
    }

    @Test
    fun theNextDayAcrossTheChange() {
        val handled = LocalDate(2027, 3, 27)
        assertEquals(
            Instant.parse("2027-03-28T06:00:00Z"),
            DailyReminder.nextAt(Instant.parse("2027-03-27T07:30:00Z"), zone, eight, handled),
        )
        assertEquals(
            Instant.parse("2026-10-25T07:00:00Z"),
            DailyReminder.nextAt(Instant.parse("2026-10-24T07:00:00Z"), zone, eight, LocalDate(2026, 10, 24)),
        )
        // 23 hours after the Saturday's time is still before Sunday's 08:00 in summer time
        assertNull(DailyReminder.dueDay(Instant.parse("2027-03-28T05:59:00Z"), zone, eight, handled))
        assertEquals(
            LocalDate(2027, 3, 28),
            DailyReminder.dueDay(Instant.parse("2027-03-28T06:00:00Z"), zone, eight, handled),
        )
    }

    @Test
    fun theLocalDayDecidesAfterMidnight() {
        // 00:15 on 20 September in Copenhagen is still the 19th in UTC
        val time = LocalTime(0, 15)
        val now = Instant.parse("2026-09-19T22:20:00Z")
        assertEquals(LocalDate(2026, 9, 20), DailyReminder.dueDay(now, zone, time, LocalDate(2026, 9, 19)))
    }
}
