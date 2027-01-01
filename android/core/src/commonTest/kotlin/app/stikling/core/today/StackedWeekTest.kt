package app.stikling.core.today

import app.stikling.core.sync.CollectionRole
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class StackedWeekTest {
    private val anchor = LocalDate(2026, 12, 30)
    private val plant = "d1ee0000-0000-4000-8000-000000000001"
    private val interval = "d1ee0000-0000-4000-8000-000000000002"

    private suspend fun week(on: LocalDate, every: Int, away: Boolean = false): WeekPageData {
        val store = TodayStore(buildJsonObject {
            putJsonArray("plants") { addJsonObject {
                put("id", plant); put("nickname", "Iris"); put("createdAt", "2026-10-25T10:00:00Z")
            } }
            putJsonArray("careIntervals") { addJsonObject {
                put("id", interval); put("kind", "Rotated"); put("startsOn", anchor.toString())
                put("every", every); put("unit", "Days")
            } }
            if (away) putJsonArray("awayStretches") { addJsonObject {
                put("id", "d1ee0000-0000-4000-8000-000000000003")
                put("from", "2026-12-31"); put("until", "2027-01-01")
            } }
        })
        return WeekPageLoader(store, store.person).load(store.space, CollectionRole.Helper, on, TimeZone.UTC, "da")
    }

    @Test fun listLeavesOutEmptyDatesButKeepsAwayAndThePlantUnderItsActualDate() = runTest {
        val data = week(anchor, every = 3, away = true)
        val rows = data.daysInList
        assertEquals(listOf(LocalDate(2026, 12, 31), LocalDate(2027, 1, 2)), rows.map { it.day })
        assertTrue(rows.first().away)
        assertEquals(0, rows.first().count)
        assertEquals(plant, rows.last().care.single().items.single().plant.id)
    }

    @Test fun aWateringCheckAloneStillLinksToItsPlant() = runTest {
        val store = TodayStore(buildJsonObject {
            putJsonObject("settings") {
                put("id", interval); put("wateringReminder", true)
            }
            putJsonArray("plants") { addJsonObject {
                put("id", plant); put("nickname", "Iris"); put("createdAt", "2026-10-25T10:00:00Z")
            } }
            putJsonArray("careLogs") {
                for ((i, date) in listOf("2026-11-25", "2026-12-02", "2026-12-09", "2026-12-16").withIndex()) {
                    addJsonObject {
                        put("id", "d1ee0000-0000-4000-8000-00000000001$i")
                        put("plantId", plant); put("kind", "Watered"); put("occurredOn", date)
                    }
                }
            }
        })
        val data = WeekPageLoader(store, store.person).load(store.space, CollectionRole.Editor, anchor, TimeZone.UTC, "en")
        val kept = data.daysInList.single()
        assertEquals(anchor, kept.day)
        assertTrue(kept.care.isEmpty())
        assertEquals(plant, kept.water.single().plant.id)
    }

    @Test fun workOnTheEighthDateEntersTheListOnlyWhenTheSevenDayWindowRolls() = runTest {
        val outside = week(anchor, every = 7)
        assertEquals(7, outside.days.size)
        assertTrue(outside.daysInList.isEmpty())
        val inside = week(LocalDate(2026, 12, 31), every = 7).daysInList.single()
        assertEquals(LocalDate(2027, 1, 6), inside.day)
        assertEquals(interval, inside.care.single().items.single().interval.id)
    }
}
