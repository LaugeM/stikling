package app.stikling.sitter

import app.stikling.core.care.*
import app.stikling.core.model.Place
import app.stikling.core.model.Plant
import app.stikling.core.model.VisitPattern
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.today.Places
import app.stikling.core.today.TodayData
import java.util.Locale
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SitterPaperPrivacyTest {
    @Test fun optingOutHidesRoomAndSpotNamesFromAllPrintedLayouts() {
        val today = LocalDate(2026, 12, 20)
        val room = Place("room", name = "PRIVATE-NURSERY")
        val spot = Place("spot", name = "PRIVATE-SHELF", roomId = room.id)
        val plant = Plant("p1", nickname = "Fern", placeId = spot.id)
        val trip = AwayStretch("trip", LocalDate(2026, 12, 21), LocalDate(2026, 12, 25))
        val data = TodayData(plants = listOf(plant), places = Places(listOf(room, spot)), stretches = listOf(trip))
        val words = SitterAndroidWords(RuntimeEnvironment.getApplication(), Locale.UK, PlantFormUnits())
        for (layout in SitterLayout.entries) {
            fun paper(hidden: Boolean): String {
                val choices = SitterChoices(layout = layout, visits = VisitPattern.EveryDay, hidePlaces = hidden)
                val page = SitterPageRules.build(SitterData(choices, null, data, emptyMap(), emptySet()),
                    today, TimeZone.UTC, words)
                return sitterHtml(page, words, emptyMap())
            }
            val shown = paper(false)
            assertTrue(shown.contains(room.name))
            assertTrue(shown.contains(spot.name))
            val hidden = paper(true)
            assertTrue(hidden.contains(plant.nickname!!))
            assertFalse(hidden.contains(room.name))
            assertFalse(hidden.contains(spot.name))
        }
    }
}
