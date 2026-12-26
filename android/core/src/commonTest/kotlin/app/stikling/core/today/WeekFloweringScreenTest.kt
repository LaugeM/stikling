package app.stikling.core.today

import app.stikling.core.respelledRows
import app.stikling.core.care.*
import app.stikling.core.goldenVectors
import app.stikling.core.model.*
import app.stikling.core.sync.CollectionRole
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

open class WeekFloweringScreenTest {
    protected open fun spell(rows: JsonObject) = rows

    private val today = LocalDate(2026, 4, 20)
    private val plant = Plant("abcdef00-1234-4567-89ab-000000000001", nickname = "Fern")
    private val interval = CareInterval("abcdef00-1234-4567-89ab-000000000002", kind = CareKind.Rotated)
    private val due = WateringDue(plant, WateringGuess(WateringForm.TopWatered, WateringMode.Interval,
        today, 7, 7, 4, 0, today, null, false, false), true, today, false)
    private val item = IntervalItem(interval, plant, null, today, today, null, "Rotate")
    private val first = WeekDay(today, listOf(due), CareIntervals.group(listOf(item), "en"), false)

    @Test
    fun theCalendarAndWeekReadTheSameRowsAsCore() = runTest {
        val cases = Json.parseToJsonElement(goldenVectors("week-flowering-screen")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 15)
        for (c in cases.map { it.jsonObject }) {
            val data = c.getValue("input").jsonObject
            val store = TodayStore(spell(data.getValue("collection").jsonObject))
            val date = LocalDate.parse(data.getValue("day").jsonPrimitive.content)
            val language = data.getValue("language").jsonPrimitive.content
            val actual = if (data.getValue("page").jsonPrimitive.content == "calendar") {
                val rows = FloweringCalendarLoader(store, TimeZone.UTC).load(store.space, date, language)
                assertEquals(setOf("plants", "floweringMarks"), store.reads)
                fun current(items: List<FloweringCurrentRow>) = buildJsonArray {
                    items.forEach { addJsonObject { put("plantId", it.plant.id); put("since", it.since.text) } }
                }
                fun past(items: List<FloweringMonthRow>) = buildJsonArray {
                    items.forEach { item -> addJsonObject {
                        put("plantId", item.plant.id)
                        putJsonArray("years") { item.years.forEach { add(it) } }
                    } }
                }
                buildJsonObject {
                    put("nextMonth", rows.nextMonth)
                    put("inFlower", current(rows.inFlower))
                    put("buds", current(rows.buds))
                    put("usually", past(rows.usually))
                    putJsonArray("months") { rows.months.forEach { add(past(it.plants)) } }
                }
            } else {
                val loaded = TodayLoader(store, store.person).load(store.space, date, TimeZone.UTC)
                buildJsonArray {
                    WeekAhead.forDay(loaded, date, TimeZone.UTC, language).forEach { day -> addJsonObject {
                        put("day", day.day.toString()); put("away", day.away)
                        putJsonArray("plants") { day.water.forEach { add(it.plant.id) } }
                    } }
                }
            }
            assertEquals(c["expected"], actual, c["name"].toString())
        }
    }

    /** The web keeps a mark without a day and leaves it out of every flowering. */
    @Test
    fun aMarkWithoutADayIsNoFlowering() = runTest {
        for (day in listOf("", ""","on":null""")) {
            for (stage in FloweringStage.entries) {
                fun rows(more: String = "") = Json.parseToJsonElement("""{"plants":[{"id":"${plant.id}","nickname":"Fern"}],
                    "floweringMarks":[{"id":"abcdef00-1234-4567-89ab-000000000003","plantId":"${plant.id}","stage":"$stage"$day}$more]}""").jsonObject
                suspend fun load(rows: JsonObject) =
                    TodayStore(rows).let { FloweringCalendarLoader(it, TimeZone.UTC).load(it.space, today, "en") }

                assertTrue(load(rows()).showsEmpty, "$stage$day")

                val known = """,{"id":"abcdef00-1234-4567-89ab-000000000004","plantId":"${plant.id}","stage":"InFlower","on":"2026-04-10"}"""
                val both = load(rows(known))
                assertEquals(listOf("2026-04-10"), both.inFlower.map { it.since.text }, "$stage$day")
                assertEquals(listOf(2026), both.months.flatMap { it.plants }.flatMap { it.years }.distinct(), "$stage$day")
            }
        }
    }

    @Test
    fun theWeeklyRowsAndTheirChosenCoversMatchTheWeb() = runTest {
        val cases = Json.parseToJsonElement(goldenVectors("week-flowering-review")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 11)
        for (c in cases.map { it.jsonObject }) {
            val data = c.getValue("input").jsonObject
            val collection = data.getValue("collection").jsonObject
            val before = collection.toString()
            val store = TodayStore(spell(collection))
            val day = LocalDate.parse(data.getValue("day").jsonPrimitive.content)
            val rows = WeekPageLoader(store, store.person).load(store.space, CollectionRole.Editor, day, TimeZone.UTC, "en")
            val first = rows.days.firstOrNull { it.day == day }
            val actual = buildJsonObject {
                putJsonArray("water") { first?.water?.forEach { add(it.plant.id) } }
                putJsonArray("care") { first?.care?.forEach { group -> group.items.forEach { add(it.plant.id) } } }
                put("cover", rows.coverPhotoIds[data.getValue("plantId").jsonPrimitive.content])
            }
            assertEquals(c["expected"], actual, c["name"].toString())
            assertEquals(before, collection.toString(), "The live records were not edited.")
        }
    }

    @Test
    fun theCalendarReadsTheLastSpellingOfNamesIdsAndStagesWithoutPollen() = runTest {
        val id = plant.id
        val rows = buildJsonObject {
            putJsonArray("plants") {
                addJsonObject {
                    put("id", id); put("nickname", "Old"); put("NICKNAME", "Current")
                    put("status", "Sold"); put("STATUS", 0)
                }
            }
            putJsonArray("floweringMarks") {
                addJsonObject {
                    put("id", "abcdef00-1234-4567-89ab-000000000088")
                    put("PLANTID", id.uppercase()); put("on", "2026-04"); put("STAGE", "Buds")
                }
            }
        }
        val store = TodayStore(rows)
        val calendar = FloweringCalendarLoader(store, TimeZone.UTC).load(store.space, today, "en")
        assertEquals("Current", calendar.buds.single().plant.nickname)
        assertEquals(listOf(2026), calendar.months[3].plants.single().years)
    }

    @Test
    fun aForecastOnlyOnTheEighthDateStillShowsSevenEmptyColumns() {
        val last = first.copy(day = today.plusDays(7))
        val days = WeekPageRules.columns(listOf(last), today)
        assertEquals((0..6).map { today.plusDays(it) }, days.map { it.day })
        assertTrue(days.all { it.count == 0 })
        assertTrue(WeekPageRules.columns(emptyList(), today).isEmpty())
    }

    @Test
    fun onlyTodayTicksWaterAndFoldsAfterSixItems() {
        val water = WeekTick(plant.id)
        val care = WeekTick(plant.id, interval.id)
        assertEquals(setOf(water, care), WeekPageRules.initialTicks(first, today))
        val tomorrow = first.copy(day = today.plusDays(1))
        assertEquals(setOf(care), WeekPageRules.initialTicks(tomorrow, today))
        val six = first.copy(water = List(5) { due })
        val seven = first.copy(water = List(6) { due })
        assertFalse(WeekPageRules.folded(six, today))
        assertTrue(WeekPageRules.folded(seven, today))
        assertFalse(WeekPageRules.folded(seven.copy(day = tomorrow.day), today))
        assertTrue(WeekPageRules.steps(first.copy(away = true), setOf(water, care), "en").isEmpty())
        assertEquals(listOf(WeekMarkStep.Water(due), WeekMarkStep.Care(first.care.single())),
            WeekPageRules.steps(first, setOf(care, water), "en"))
        assertTrue(WeekPageRules.steps(first, setOf(WeekTick("not-on-this-day")), "en").isEmpty())
    }

    @Test
    fun theWeekPageIsForHelpersAndEditorsButOnlyEditorsCanOpenGoingAway() = runTest {
        val empty = buildJsonObject {}
        for (role in CollectionRole.entries) {
            val store = TodayStore(empty)
            val loader = WeekPageLoader(store, store.person)
            if (role == CollectionRole.Viewer) {
                assertFailsWith<IllegalArgumentException> { loader.load(store.space, role, today, TimeZone.UTC, "en") }
            } else {
                val data = loader.load(store.space, role, today, TimeZone.UTC, "en")
                assertTrue(data.days.isEmpty())
                assertEquals(role == CollectionRole.Editor, data.offersGoingAway)
            }
        }
    }

    @Test
    fun pickingFutureWaterAndCareWritesTodayAndKeepsTheSavedIdsForUndo() {
        val store = TodayStore(buildJsonObject {})
        var counter = 500
        val ctx = WriteContext(store.space, Instant.parse("2026-04-20T12:00:00Z"), TimeZone.UTC,
            "abcdef00-1234-4567-89ab-000000000020") { "abcdef00-1234-4567-89ab-" + (++counter).toString().padStart(12, '0') }
        val picks = WeekPageRules.steps(first.copy(day = today.plusDays(3)), setOf(WeekTick(plant.id), WeekTick(plant.id, interval.id)), "en")
        var saved = WeekLogReceipt()
        val rows = mutableListOf<app.stikling.core.storage.RawRecord>()
        for (step in picks) {
            val result = step.writes(rows.toList(), ctx, CollectionRole.Helper)
            rows += result.writes.filterIsInstance<RecordWrite.New>().map { it.record }
            saved = saved.after(step, result.entryIds)
        }
        assertEquals(listOf("Watered", "Rotated"), rows.map { it.data.getValue("kind").jsonPrimitive.content })
        assertTrue(rows.all { it.data.getValue("occurredOn").jsonPrimitive.content == today.toString() })
        assertEquals(2, saved.count)
        assertEquals(rows.map { it.key.id }, saved.undo(rows, ctx, CollectionRole.Helper).filterIsInstance<RecordWrite.Edit>().map { it.key.id })
        assertFailsWith<IllegalArgumentException> { picks.first().writes(rows, ctx, CollectionRole.Viewer) }
    }
}

/** The same vectors with every field name spelled another way, so a read by an exact name shows. */
class RespelledWeekFloweringScreenTest : WeekFloweringScreenTest() {
    override fun spell(rows: JsonObject) = rows.respelledRows()
}
