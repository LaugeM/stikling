package app.stikling.core.today

import app.stikling.core.care.CareKind
import app.stikling.core.care.CareLog
import app.stikling.core.model.CareInterval
import app.stikling.core.model.CareScope
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.IntervalUnit
import app.stikling.core.model.Place
import app.stikling.core.model.Plant
import app.stikling.core.model.PlantStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

class CareIntervalsFirstDueTest {
    private val zone = TimeZone.UTC
    private val created = Instant.parse("2026-01-01T10:00:00Z")
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    @Test
    fun firstDueMatchesEveryScopeSkipsDormantForFeedsAndUsesLatestLiveLog() {
        val kitchen = Place(id(10), "Kitchen")
        val sill = Place(id(11), "Window", roomId = kitchen.id)
        val places = Places(listOf(kitchen, sill))

        val fern = Plant(id(1), nickname = "Fern", placeId = sill.id, tags = listOf("  Tropical  Shade "), createdAt = created)
        val monstera = Plant(id(2), nickname = "Monstera", medium = GrowingMedium.Leca, createdAt = created)
        val dormant = Plant(id(3), nickname = "Caladium", dormantSince = LocalDate(2026, 1, 5), createdAt = created)
        val gone = Plant(id(4), nickname = "Gone", status = PlantStatus.Sold, createdAt = created)
        val plants = listOf(fern, monstera, dormant, gone)

        val logs = listOf(
            // Older and newer live logs for fern, plus a newer deleted log that must be ignored
            CareLog(id(20), fern.id, LocalDate(2026, 2, 1), CareKind.Fertilised),
            CareLog(id(21), fern.id, LocalDate(2026, 2, 10), CareKind.Fertilised),
            CareLog(id(22), fern.id, LocalDate(2026, 2, 20), CareKind.Fertilised, deletedAt = created),
            // Watering log does not count for a Fertilised interval
            CareLog(id(23), monstera.id, LocalDate(2026, 2, 15), CareKind.Watered),
            // Reservoir ownKindId must never count
            CareLog(id(24), monstera.id, LocalDate(2026, 2, 16), CareKind.Fertilised, ownKindId = "3271b0ba-716f-4e1d-9872-565911c5d149"),
            // Log for dormant plant
            CareLog(id(25), dormant.id, LocalDate(2026, 2, 25), CareKind.Pruned),
        )

        val feedAll = CareInterval(
            id = id(50), kind = CareKind.Fertilised, every = 2, unit = IntervalUnit.Weeks,
            scope = CareScope.Everywhere, startsOn = LocalDate(2026, 2, 1),
        )
        // monstera has no matching log -> startsOn 2026-02-01 + 2w = 2026-02-15; fern last=2026-02-10 + 2w = 2026-02-24; dormant skipped!
        assertEquals(
            LocalDate(2026, 2, 15) to LocalDate(2026, 2, 24),
            CareIntervals.firstDue(feedAll, plants, places, logs, zone),
        )

        // Semi-hydro only covers monstera
        assertEquals(
            LocalDate(2026, 2, 15) to LocalDate(2026, 2, 15),
            CareIntervals.firstDue(feedAll.copy(onlySemiHydro = true), plants, places, logs, zone),
        )

        // Room covers spot inside room
        assertEquals(
            LocalDate(2026, 2, 24) to LocalDate(2026, 2, 24),
            CareIntervals.firstDue(feedAll.copy(scope = CareScope.Room, placeId = kitchen.id), plants, places, logs, zone),
        )

        // Tag collapses spaces & ignores case
        assertEquals(
            LocalDate(2026, 2, 24) to LocalDate(2026, 2, 24),
            CareIntervals.firstDue(feedAll.copy(scope = CareScope.Tag, tag = "tropical shade"), plants, places, logs, zone),
        )

        // PickedPlants for Pruned includes dormant plant
        val prunePicked = CareInterval(
            id = id(51), kind = CareKind.Pruned, every = 1, unit = IntervalUnit.Weeks,
            scope = CareScope.PickedPlants, plantIds = listOf(dormant.id, fern.id), startsOn = LocalDate(2026, 2, 1),
        )
        assertEquals(
            LocalDate(2026, 2, 8) to LocalDate(2026, 3, 4),
            CareIntervals.firstDue(prunePicked, plants, places, logs, zone),
        )

        // Invalid interval or empty scope returns null
        assertNull(CareIntervals.firstDue(feedAll.copy(every = 0), plants, places, logs, zone))
        assertNull(CareIntervals.firstDue(feedAll.copy(scope = CareScope.PickedPlants, plantIds = listOf(gone.id)), plants, places, logs, zone))
    }
}
