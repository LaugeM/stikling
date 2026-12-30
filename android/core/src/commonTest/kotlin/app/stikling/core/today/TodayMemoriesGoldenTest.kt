package app.stikling.core.today

import app.stikling.core.goldenVectors
import app.stikling.core.model.LooseDate
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.FixedOffsetTimeZone
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TodayMemoriesGoldenTest {
    @Test fun photosAnniversariesAndPromotionFollowCSharp() = runTest {
        val cases = Json.parseToJsonElement(goldenVectors("today-memories")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 13)
        for (case in cases.map { it.jsonObject }) {
            val input = case.getValue("input").jsonObject
            val store = TodayStore(input.getValue("collection").jsonObject)
            val zone = FixedOffsetTimeZone(UtcOffset(hours = input.getValue("offset").jsonPrimitive.int))
            val today = LocalDate.parse(input.getValue("today").jsonPrimitive.content)
            val language = input.getValue("lang").jsonPrimitive.content
            val data = TodayLoader(store, store.person).load(store.space, today, zone)
            val pick = TodayMemories.pick(data.plants, data.photos, today, zone, language)
            val anniversaries = TodayMemories.anniversaries(data.plants, today, data.putOffs, language)
            val result = buildJsonObject {
                put("memory", pick?.let { m -> buildJsonObject {
                    put("plant", m.plant.id); put("old", m.old.id); put("newest", m.newest.id); put("months", m.months)
                    put("oldAge", photoAge(m.plant.acquiredOn, m.old.takenAt.toLocalDateTime(zone).date)?.example(language))
                    put("newestAge", photoAge(m.plant.acquiredOn, m.newest.takenAt.toLocalDateTime(zone).date)?.example(language))
                } } ?: JsonNull)
                putJsonArray("anniversaries") { anniversaries.forEach { a -> addJsonObject {
                    put("plant", a.plant.id); put("years", a.years); put("key", a.key); put("backOn", a.backOn.toString())
                } } }
                put("season", TodayMemories.season(today, data.settings.yearHiddenFor))
            }
            assertEquals(case.getValue("expected"), result, case.getValue("name").toString())
        }
    }

    /** Format only, to compare the rule's numeric result with PhotoDayCount's localized string. */
    private fun MemoryAge.example(lang: String): String {
        val da = lang == "da"
        val d = days
        if (d == 0) return if (da) "første dag" else "first day"
        if (d != null) return "$d " + (if (da) if (d == 1) "dag" else "dage" else if (d == 1) "day" else "days")
        val years = months / 12
        val rest = months % 12
        return listOfNotNull(years.takeIf { it > 0 }?.let { "$it " + if (da) "år" else "yr" },
            rest.takeIf { it > 0 }?.let { "$it " + if (da) "md." else "mo" }).joinToString(" ")
    }

    @Test fun partialAcquisitionAndShortMonthsNeverInventAnAge() {
        val late = LooseDate("2025-01-31")
        assertNull(photoAge(late, LocalDate(2025, 1, 30)))
        assertEquals(MemoryAge(days = 28), photoAge(late, LocalDate(2025, 2, 28)))
        assertEquals(MemoryAge(months = 1), photoAge(late, LocalDate(2025, 3, 1)))
        assertNull(photoAge(LooseDate("2025-01"), LocalDate(2025, 1, 30)))
        assertNull(photoAge(LooseDate("2025"), LocalDate(2026, 1, 1)))
    }
}
