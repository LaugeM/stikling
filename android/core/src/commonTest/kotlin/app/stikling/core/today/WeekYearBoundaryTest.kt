package app.stikling.core.today

import app.stikling.core.model.FloweringMark
import app.stikling.core.model.FloweringStage
import app.stikling.core.model.LooseDate
import app.stikling.core.model.Plant
import app.stikling.core.sync.CollectionRole
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class WeekYearBoundaryTest {
    private val anchor = LocalDate(2027, 1, 1)
    private fun id(n: Int) = "efe00000-1111-4000-8000-" + n.toString().padStart(12, '0')

    @Test fun pastFlowerWithWebWhitespaceStaysInTheCorrectDecember() = runTest {
        // LooseDate.TryParse trims .NET whitespace before reading all three precisions.
        val store = TodayStore(buildJsonObject {
            putJsonArray("plants") { addJsonObject { put("id", id(1)); put("nickname", "Iris") } }
            putJsonArray("floweringMarks") {
                addJsonObject { put("id", id(2)); put("plantId", id(1)); put("stage", "InFlower")
                    put("on", "\u00852026-12-31\u0085") }
            }
        })
        val rows = FloweringCalendarLoader(store, TimeZone.UTC).load(store.space, anchor, "en")
        assertEquals("2026-12-31", rows.inFlower.single().since.text)
        assertEquals(listOf(2026), rows.months[11].plants.single().years)
        assertEquals(listOf(2027), rows.months[0].plants.single().years)
    }

    @Test fun monthAndCurrentListsUseTheSameNameOrderAsTheWeb() {
        for (language in listOf("da", "en")) for (names in listOf(
            listOf("Ab", "A-b", "A b"), listOf("A b", "A-b", "Ab"))) {
            val plants = names.mapIndexed { i, name -> Plant(id(1 + i), nickname = name) }
            val marks = plants.mapIndexed { i, p -> FloweringMark(id(4 + i), p.id, FloweringStage.InFlower, LooseDate("2026-12-30")) }
            val rows = FloweringCalendarRules.build(plants, marks, anchor, language)
            val expected = listOf("A b", "A-b", "Ab")
            assertEquals(expected, rows.inFlower.map { it.plant.nickname }, language)
            assertEquals(expected, rows.months[0].plants.map { it.plant.nickname }, language)
        }
    }

    @Test fun theWeekStartsOnSaturdayAndItsSundayOrMondayRoundIsNotShifted() = runTest {
        val today = LocalDate(2022, 12, 31) // Saturday
        for (language in listOf("da", "en")) for ((weekday, expected) in listOf(
            "Sunday" to LocalDate(2023, 1, 1), "Monday" to LocalDate(2023, 1, 2))) {
            val store = TodayStore(buildJsonObject {
                putJsonObject("settings") {
                    put("id", id(1)); putJsonArray("roundDays") { add(weekday) }
                }
                putJsonArray("plants") { addJsonObject {
                    put("id", id(2)); put("nickname", "Iris"); put("createdAt", "2022-12-01T10:00:00Z")
                } }
                putJsonArray("careIntervals") { addJsonObject {
                    put("id", id(3)); put("kind", "Rotated"); put("startsOn", "2022-12-25")
                    put("every", 9); put("unit", "Days")
                } }
            })
            val days = WeekPageLoader(store, store.person)
                .load(store.space, CollectionRole.Editor, today, TimeZone.UTC, language).days
            assertEquals(today, days.first().day)
            assertEquals(LocalDate(2023, 1, 6), days.last().day)
            assertEquals(expected, days.single { it.care.isNotEmpty() }.day, "$language $weekday")
        }
    }

    @Test fun sevenDatesStartTodayInEachZoneEvenWhenTheWeekOrYearDiffers() {
        val instant = Instant.parse("2023-01-01T04:30:00Z")
        for ((zone,expected) in listOf("-05:00" to "2022-12-31", "+01:00" to "2023-01-01")) {
            val today = instant.toLocalDateTime(TimeZone.of(zone)).date
            assertEquals(LocalDate.parse(expected), today)
            val last = LocalDate.fromEpochDays(today.toEpochDays()+6)
            val days = WeekPageRules.columns(listOf(WeekDay(last, emptyList(), emptyList(), true)), today)
            assertEquals((0..6).map { today.toEpochDays() + it }, days.map { it.day.toEpochDays() })
            assertTrue(days.last().away)
            val plants = listOf(Plant(id(1), nickname="Fern"))
            val marks = listOf(FloweringMark(id(2), id(1), FloweringStage.InFlower, LooseDate("2022-01-05")),
                FloweringMark(id(3), id(1), FloweringStage.Done, LooseDate("2022-01-09")))
            val calendar = FloweringCalendarRules.build(plants, marks, today, "da")
            assertEquals(if (today.year==2022) 1 else 2, calendar.nextMonth)
            assertEquals(if (today.year==2022) listOf(2022) else emptyList(), calendar.usually.flatMap { it.years })
        }
    }
}
