package app.stikling.core.today

import app.stikling.core.model.Plant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class TodayNamedZonesJvmTest {
    private val zone = TimeZone.of("Europe/Copenhagen")

    @Test
    fun projectedWallTimeMovesAcrossTheGapAndChoosesStandardTimeInTheOverlap() {
        val march = Instant.parse("2026-03-28T01:30:00Z")
        assertEquals(Instant.parse("2026-03-29T01:30:00Z"), shifted(march, LocalDate(2026, 3, 29), zone))
        val october = Instant.parse("2026-10-24T00:30:00Z")
        assertEquals(Instant.parse("2026-10-25T01:30:00Z"), shifted(october, LocalDate(2026, 10, 25), zone))
    }

    @Test
    fun noticesUseTheLocalDayAfterMidnight() {
        val start = LocalDate(2026, 9, 6)
        val data = TodayData(plants = listOf(Plant("a", nickname = "Fern", quarantinedSince = start)))
        val days = TodayNotice.days(data, Instant.parse("2026-09-19T22:30:00Z"), zone, 1)
        assertEquals(LocalDate(2026, 9, 20), days.single().day)
    }
}
