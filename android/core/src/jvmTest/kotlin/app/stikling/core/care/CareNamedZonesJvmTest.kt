package app.stikling.core.care

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * The named-zone cases, which need the runtime's time zone database. The Node that runs the JS
 * tests on this machine has none (only UTC, GMT and fixed offsets), so these run on the JVM only.
 */
class CareNamedZonesJvmTest {
    private val utc = TimeZone.UTC

    @Test
    fun hemisphereComesFromNamedZones() {
        // Southern zones without summer time, known by their names
        assertEquals(Hemisphere.Southern, Seasons.hemisphereOf(TimeZone.of("Australia/Sydney"), 2026))
        assertEquals(Hemisphere.Southern, Seasons.hemisphereOf(TimeZone.of("Pacific/Auckland"), 2026))
        assertEquals(Hemisphere.Southern, Seasons.hemisphereOf(TimeZone.of("America/Argentina/Buenos_Aires"), 2026))
        // On summer time in mid January, in the south
        assertEquals(Hemisphere.Southern, Seasons.hemisphereOf(TimeZone.of("Pacific/Norfolk"), 2026))
        // Northern zones, on summer time in mid July
        assertEquals(Hemisphere.Northern, Seasons.hemisphereOf(TimeZone.of("Europe/Copenhagen"), 2026))
        assertEquals(Hemisphere.Northern, Seasons.hemisphereOf(TimeZone.of("America/New_York"), 2026))
        // Near the equator, with no summer time to tell the hemispheres apart
        assertEquals(Hemisphere.Northern, Seasons.hemisphereOf(TimeZone.of("Africa/Nairobi"), 2026))
    }

    @Test
    fun theLocalDayIsReadInANamedZone() {
        val plant = PlantCareSubject(id = "plant")
        val timeline = listOf(
            TimelineEntry(
                id = "entry-1",
                subjectId = plant.id,
                subjectType = SubjectType.Plant,
                kind = TimelineKind.Change,
                text = "Went dormant",
                occurredAt = Instant.parse("2026-01-01T02:00:00Z"),
            ),
            TimelineEntry(
                id = "entry-2",
                subjectId = plant.id,
                subjectType = SubjectType.Plant,
                kind = TimelineKind.Change,
                text = "Woke up from dormancy",
                occurredAt = Instant.parse("2026-01-02T02:00:00Z"),
            ),
        )
        // In New York it is still the evening of 31 December
        assertEquals(
            listOf(LocalDate(2025, 12, 31)),
            DormantPeriods.of(plant, timeline, TimeZone.of("America/New_York")).starts,
        )
        assertEquals(listOf(LocalDate(2026, 1, 1)), DormantPeriods.of(plant, timeline, utc).starts)
    }
}
