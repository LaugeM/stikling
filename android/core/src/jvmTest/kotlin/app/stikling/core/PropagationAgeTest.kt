package app.stikling.core

import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class PropagationAgeTest {
    @Test
    fun countsCalendarDaysIncludingLeapDay() {
        val age = Json.decodeFromString<PropagationAge>("""{"startedOn":"2024-02-28"}""")
        assertEquals(2, age.daysSinceStart(LocalDate(2024, 3, 1)))
    }

    @Test
    fun ageIsZeroOnOrBeforeTheStartDate() {
        val age = PropagationAge(LocalDate(2026, 1, 1))
        assertEquals(0, age.daysSinceStart(age.startedOn))
        assertEquals(0, age.daysSinceStart(LocalDate(2025, 12, 31)))
    }
}
