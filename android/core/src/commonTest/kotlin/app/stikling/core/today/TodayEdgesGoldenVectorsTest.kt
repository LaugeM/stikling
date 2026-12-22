package app.stikling.core.today

import app.stikling.core.goldenVectors
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.*
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

/** Compare production sections, room cards and round answers to the C# fixture. */
internal suspend fun checkTodayEdges(zoneName: String, zone: TimeZone): Int {
    val rows = Json.parseToJsonElement(goldenVectors("today-edges")).jsonObject.getValue("cases").jsonArray
    val selected = rows.map { it.jsonObject }.filter { it.getValue("input").jsonObject.getValue("zone").jsonPrimitive.content == zoneName }
    val failures = mutableListOf<String>()
    for (row in selected) {
        val input = row.getValue("input").jsonObject
        val now = Instant.parse(input.getValue("now").jsonPrimitive.content)
        val local = now.toLocalDateTime(zone)
        val day = local.date
        val collection = input.getValue("collection").jsonObject
        val data = TodayStore(collection).let { TodayLoader(it, it.person).load(it.space, day, zone) }
        val events = TodayStore(collection).let { TodayLoader(it, it.person).timeline(it.space, zone) }
        val sections = TodaySections.forDay(data, day, zone, now)
        val cards = GoingRound.forPlace(input.getValue("roomId").jsonPrimitive.content, data, day, zone)
        val answers = GoingRound.days(cards, data.careLogs, events, day, zone)
        val actual = buildJsonObject {
            put("day", day.toString())
            put("localHour", local.hour)
            put("localMinute", local.minute)
            put("offsetMinutes", zone.offsetAt(now).totalSeconds / 60)
            put("dueCount", sections.dueCount)
            putJsonArray("waterNow") { sections.waterNow.forEach { add(it.plant.id) } }
            putJsonArray("waterComing") { sections.waterComing.forEach { add(it.plant.id) } }
            putJsonArray("rest") {
                sections.restNow.forEach { item -> addJsonObject {
                    put("id", item.plant.id); put("windowStart", item.windowStart.toString())
                } }
            }
            putJsonArray("roundDue") { GoingRound.forDue(data, day, zone).forEach { add(it.subject.id) } }
            putJsonArray("placeCards") {
                cards.forEach { card -> addJsonObject {
                    put("id", card.subject.id); put("dueNow", card.dueNow)
                    put("lastWatered", card.guess?.lastWatered?.toString()); put("checkOn", card.guess?.checkOn?.toString())
                } }
            }
            putJsonArray("answered") {
                answers.forEach { item -> addJsonObject {
                    put("wateredId", item.wateredId); put("lookedOverId", item.lookedOverId)
                    put("photo", item.photo); put("any", item.any)
                } }
            }
            put("startAt", GoingRound.startAt(cards, answers))
        }
        val expected = row.getValue("expected").jsonObject
        for (key in actual.keys + expected.keys) if (actual[key] != expected[key]) {
            failures += "${row.getValue("name")}, $key: expected ${expected[key]}, got ${actual[key]}"
        }
    }
    assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    return selected.size
}

class TodayEdgesGoldenVectorsTest {
    @Test
    fun utcCalendarEdgesMatchCore() = runTest {
        assertEquals(12, checkTodayEdges("UTC", TimeZone.UTC))
    }
}
