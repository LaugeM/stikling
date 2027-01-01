package app.stikling.core.plants

import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storedRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

/** Synthetic stored care rows all the way through the plant reader, as for the normal offline profile. */
class PlantCareCalendarTest {
    private val today = LocalDate(2024, 3, 5)
    private fun id(n: Int) = "abcdef00-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private val logs = mutableListOf<String>()
    private fun log(kind: String, on: String, more: String = "", plant: Int = 1) {
        logs += """{"id":"${id(10 + logs.size)}","plantId":"${id(plant)}","kind":"$kind","occurredOn":"$on"$more}"""
    }
    private suspend fun page(role: CollectionRole = CollectionRole.Viewer, respell: Boolean = false): PlantPage {
        val empty = TodayStore(JsonObject(emptyMap()))
        val store = object : RecordStore by empty {
            override suspend fun list(space: RecordSpace, kind: String) = (when (kind) {
                "plants" -> listOf(1, 2).map { """{"id":"${id(it)}","nickname":"Calendar fern $it"}""" }
                "careLogs" -> logs
                else -> emptyList()
            }).map { storedRecord(space, kind, it, respell) }
            override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
                list(space, kind).filter { it.key.id in ids }
        }
        return PlantReader(store, empty.space, TimeZone.UTC).page(id(1), "da", id(90), role, today)!!
    }

    @Test fun noGridWithoutRelevantLiveCareForThisPlantWithinTheRollingYear() = runTest {
        assertNull(careCalendar(page().diary, today))
        log("MoistureReading", "2024-02-20", plant = 2)
        log("Watered", "2024-02-20", ""","deletedAt":"2024-03-01T00:00:00Z"""")
        log("Fertilised", "2023-03-31")
        log("ToppedUp", "2024-03-06")
        log("Rotated", "2024-03-01")
        log("Harvested", "2024-02-05")
        log("92", "2024-02-07")
        assertNull(careCalendar(page().diary, today))
    }

    @Test fun newestFirstUpToTwelveCalendarMonthsIncludingLeapDayAndAnEmptyMonth() = runTest {
        log("Watered", "2023-04-01")
        log("MoistureReading", "2023-03-31")
        log("Fertilised", "2024-02-29")
        val c = assertNotNull(careCalendar(page().diary, today))
        assertEquals(12, c.months.size)
        assertEquals(LocalDate(2024, 3, 1), c.months.first().start)
        assertEquals(LocalDate(2023, 4, 1), c.months.last().start)
        assertEquals(listOf(31,29,31,31,30,31,30,31,31,30,31,30), c.months.map { it.days.size })
        assertEquals(CareDayMark.Fed, c.months[1].days.last().mark)
        assertTrue(c.months[2].days.all { it.mark == CareDayMark.None })
        assertEquals(listOf(1, 1, 0), listOf(c.waterings, c.feeds, c.readings))
    }

    @Test fun strongestDailyMarkButEachEntryCountsAndAFeedIdOrNamelessProductCounts() = runTest {
        log("Fertilised", "2024-03-01")
        log("Watered", "2024-03-01")
        log("MoistureReading", "2024-03-01")
        log("MoistureReading", "2024-03-02")
        log("Watered", "2024-03-02", ""","feedName":"Name alone","products":[null]""")
        log("ToppedUp", "2024-03-03", ""","feedId":"00000000-0000-0000-0000-000000000000"""")
        log("Watered", "2024-03-04", ""","products":[{}]""")
        log("MoistureReading", "2024-03-05")
        // A kind that counts as watering is a real watering in the calendar, like CareCalendar.MarkFor.
        log("Watered", "2024-03-02", ""","ownKindId":"${id(80)}"""")
        for (respell in listOf(false, true)) for (role in CollectionRole.entries) {
            val c = assertNotNull(careCalendar(page(role, respell).diary, today))
            assertEquals(1, c.months.size)
            assertEquals(listOf(5, 3, 3), listOf(c.waterings, c.feeds, c.readings))
            assertEquals(listOf(CareDayMark.Fed, CareDayMark.Watered, CareDayMark.Fed, CareDayMark.Fed, CareDayMark.Reading),
                c.months.single().days.take(5).map { it.mark })
        }
    }

    @Test fun localDayControlsFutureMarksAndAnOldYearWithoutReadingTheStoreAgain() = runTest {
        log("ToppedUp", "2024-03-02")
        log("MoistureReading", "2024-03-06")
        log("Fertilised", "2024-04-01")
        val diary = page().diary
        val now = assertNotNull(careCalendar(diary, today))
        assertEquals(listOf(1, 0, 0), listOf(now.waterings, now.feeds, now.readings))
        val days = now.months.single().days
        assertTrue(days.take(5).none { it.future })
        assertTrue(days.drop(5).all { it.future })
        assertEquals(CareDayMark.Reading, days[5].mark)
        val tomorrow = assertNotNull(careCalendar(diary, LocalDate(2024,3,6)))
        assertFalse(tomorrow.months.single().days[5].future)
        assertEquals(1, tomorrow.readings)
        assertNull(careCalendar(diary, LocalDate(2025,4,1)))
    }
}
