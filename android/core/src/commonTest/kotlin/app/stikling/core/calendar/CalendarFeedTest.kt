package app.stikling.core.calendar

import app.stikling.core.care.*
import app.stikling.core.model.*
import app.stikling.core.today.*
import kotlinx.datetime.*
import kotlin.test.*
import kotlin.time.Instant

/** The same fixed date, flags, four weekly entries and expected text as CalendarFeedTests.cs. */
class CalendarFeedTest {
    private val now = Instant.parse("2026-04-20T12:00:00Z")
    private val today = LocalDate(2026, 4, 20)
    private val zone = TimeZone.UTC
    private val fern = Plant("fern", nickname = "Fern", attention = Attention("Yellow leaves", today.plusDays(-1)))
    private val ficus = Plant("ficus", nickname = "Ficus")
    private val weekly = (0 until 4).map { CareLog("log$it", ficus.id, today.plusDays(-7 - 7 * it)) }
    private val data = TodayData(plants = listOf(fern, ficus), careLogs = weekly, settings = UserSettings(wateringReminder = true))

    @Test fun flaggedPlantAndSoilCheckShareOneAllDayEvent() {
        val day = CalendarFeed.days(data, now, zone, "en").single { it.day == today }
        assertEquals("Stikling: Fern needs attention · Check the soil of Ficus", day.title)
        assertEquals("Fern needs attention\nCheck the soil of Ficus\n\nOpen Today: https://stikling.app/", day.description)
        assertEquals(30, CalendarFeed.days(data, now, zone, "en").size)
    }

    @Test fun leaveOutBlankAwayAndUnknownGroups() {
        val single = TodayData(plants = listOf(fern))
        assertTrue(CalendarFeed.days(TodayData(), now, zone, "en").isEmpty())
        assertTrue(CalendarFeed.days(single, now, zone, "en", setOf("plants")).isEmpty())
        assertEquals("Stikling: Check the soil of Ficus", CalendarFeed.days(data, now, zone, "en", setOf("plants")).first().title)
        assertEquals(CalendarFeed.days(data, now, zone, "da"), CalendarFeed.days(data, now, zone, "da", setOf("from-the-future")))
        val away = single.copy(stretches = listOf(AwayStretch("trip", today.plusDays(1), today.plusDays(4))))
        assertEquals(listOf(today, today.plusDays(4), today.plusDays(5)), CalendarFeed.days(away, now, zone, "en", days = 6).map { it.day })
    }

    @Test fun fullDescriptionListsTwentyPartsAndCountsTheRestInEachLanguage() {
        val parts = (1..23).map { "Part $it" }
        assertEquals(listOf("Part 20", "and 3 more", "", "Open Today: url"), CalendarFeed.describe(parts, "url", "en").lines().takeLast(4))
        assertEquals(listOf("Part 20", "og 3 til", "", "Åbn \"I dag\": url"), CalendarFeed.describe(parts, "url", "da").lines().takeLast(4))
        val five = (1..5).map(Int::toString)
        assertEquals(five.joinToString(" · "), TodayNotice.join(five))
        assertEquals("1 · 2 · 3 · 4 · and 2 more", TodayNotice.join(five + "6"))
    }

    @Test fun longTitlesAndDescriptionsNeverSplitUtf16Surrogates() {
        val long = "🌿".repeat(1200)
        val day = CalendarFeed.days(TodayData(plants = listOf(fern.copy(nickname = long))), now, zone, "en", days = 1).single()
        for ((text, max) in listOf(day.title to 200, day.description to 2000)) {
            assertTrue(text.length <= max)
            assertTrue(text.endsWith("…"))
            assertFalse(text[text.lastIndex - 1].isHighSurrogate())
        }
    }
}
