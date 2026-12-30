package app.stikling.core.plants

import app.stikling.core.care.TimelineKind
import app.stikling.core.model.LooseDate
import app.stikling.core.model.Plant
import app.stikling.core.problems.PlantChangeKind
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class RecentChangesTest {
    @Test
    fun onlyTheLatestMoveAndAnExactArrivalWithinTheWindowCount() {
        val today = LocalDate(2026, 12, 15)
        val plant = Plant("p", placeId = "room", acquiredOn = LooseDate("2026-12-01"))
        val diary = listOf(14, 12).map { day ->
            DiaryDay(LocalDate(2026, 12, day), emptyList(), listOf(
                DiaryLine("move", Instant.fromEpochMilliseconds(0), null, "Moved to Shelf", emptyList(), TimelineKind.Change),
            ))
        }
        assertEquals(emptyList(), recentChanges(plant, diary, today, 0))
        assertEquals(listOf(PlantChangeKind.Moved), recentChanges(plant, diary, today, 7).map { it.kind })
        assertEquals(listOf(1, 14), recentChanges(plant, diary, today, 14).map { it.day.day })
        val loose = plant.copy(placeId = null, acquiredOn = LooseDate("2026-12"))
        assertEquals(emptyList(), recentChanges(loose, diary, today, 28))
    }
}
