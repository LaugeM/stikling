package app.stikling.core.today

import app.stikling.core.care.CareKind
import app.stikling.core.care.CareLog
import app.stikling.core.care.SitterMethod
import app.stikling.core.care.WateringForm
import app.stikling.core.care.WateringMode
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.model.UserSettings
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class SoilCheckAdviceTest {
    private val today = LocalDate(2026, 4, 20)
    private val zone = TimeZone.UTC
    private val now = Instant.parse("2026-04-20T12:00:00Z")
    private fun day(offset: Int) = LocalDate.fromEpochDays(today.toEpochDays() + offset)
    private fun id(n: Int) = "80150000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun plant(n: Int, fields: String = "") = requireNotNull(RecordReader(zone).decode<Plant>(
        Json.parseToJsonElement("""{"id":"${id(n)}"$fields}""").jsonObject,
    ))
    private fun weekly(p: Plant, ago: Int = 14) = (0..4).map {
        CareLog("${p.id}-$it", p.id, day(-ago - 7 * it))
    }
    private fun board(plants: List<Plant>, logs: List<CareLog>) = TodaySections.forDay(
        TodayData(plants = plants, careLogs = logs, settings = UserSettings(wateringReminder = true)), today, zone, now,
    )

    @Test fun liveRecordsGiveOneLinePerChosenMethodInWebOrder() = runTest {
        // The last field spelling wins. As with the web enum, names and stored enum numbers both work.
        val plants = listOf(
            """{"id":"${id(1)}","nickname":"A","waterBy":"Soak"}""",
            """{"id":"${id(2)}","nickname":"B","waterBy":"Soak","WATERBY":"bOtToM"}""",
            """{"id":"${id(3)}","nickname":"C","waterBy":1}""",
            """{"id":"${id(4)}","nickname":"D","waterBy":"Soak"}""",
            """{"id":"${id(5)}","nickname":"E"}""",
        )
        val logs = (1..5).flatMap { n -> (0..4).map { i ->
            """{"id":"${id(100 + n * 10 + i)}","plantId":"${id(n)}","occurredOn":"${day(-14 - 7 * i)}","kind":"Watered"}"""
        } }
        val store = TodayStore(Json.parseToJsonElement("""{
            "settings":{"id":"$SETTINGS_ID","wateringReminder":true},
            "plants":[${plants.joinToString(",")}],"careLogs":[${logs.joinToString(",")}]
        }""").jsonObject)
        val data = TodayLoader(store, store.person).load(store.space, today, zone)
        assertEquals(0, data.unreadable)
        val sections = TodaySections.forDay(data, today, zone, now)
        assertEquals(5, sections.waterNow.size)
        assertEquals(listOf(SitterMethod.Bottom, SitterMethod.Top, SitterMethod.Soak), sections.soilCheckMethods())
    }

    @Test fun missingNullAndFutureMethodsKeepTheGeneralTipsAndDoNotChangeReminders() {
        val plants = listOf(plant(1), plant(2, ""","waterBy":null"""), plant(3, ""","waterBy":77"""))
        val logs = plants.flatMap { weekly(it) }
        val sections = board(plants, logs)
        assertEquals(plants.map { it.id }.toSet(), sections.waterNow.map { it.plant.id }.toSet())
        assertEquals(emptyList(), sections.soilCheckMethods())
        assertEquals(sections.waterNow.map { it.guess }, board(plants.map { it.copy(waterBy = null) }, logs).waterNow.map { it.guess })
    }

    @Test fun upcomingReservoirInWaterAndMeterNeverSupplyMethodLines() {
        val eligible = plant(1, ""","waterBy":"Bottom"""")
        val upcoming = plant(2, ""","waterBy":"Soak"""")
        val reservoir = plant(3, ""","waterBy":"Top","waterInOuterPot":true""")
        val inWater = plant(4, ""","waterBy":"Top","medium":"Water"""")
        val meter = plant(5, ""","waterBy":"Soak"""")
        val logs = weekly(eligible) + weekly(upcoming, ago = 6) + weekly(reservoir) + weekly(inWater) +
            weekly(meter) + CareLog(id(99), meter.id, day(-16), CareKind.MoistureReading, moisture = 2)
        val sections = board(listOf(eligible, upcoming, reservoir, inWater, meter), logs)
        assertEquals(upcoming.id, sections.waterComing.single().plant.id)
        assertEquals(WateringForm.Reservoir, sections.waterNow.single { it.plant == reservoir }.guess.form)
        assertEquals(WateringForm.InWater, sections.waterNow.single { it.plant == inWater }.guess.form)
        assertEquals(WateringMode.Meter, sections.waterNow.single { it.plant == meter }.guess.mode)
        assertEquals(listOf(SitterMethod.Bottom), sections.soilCheckMethods())
        assertNull(board(listOf(upcoming, reservoir, inWater, meter), logs).soilCheckMethods())
    }

    @Test fun anEmptyBoardAndAPlantWithNoWateringHistoryHaveNoDisclosure() {
        assertNull(board(emptyList(), emptyList()).soilCheckMethods())
        assertNull(board(listOf(plant(1, ""","waterBy":"Top"""")), emptyList()).soilCheckMethods())
    }

    @Test fun freshCareRemovesOnlyTheMethodNoLongerDueAndThenTheWholeDisclosure() {
        val bottom = plant(1, ""","waterBy":"Bottom"""")
        val soak = plant(2, ""","waterBy":"Soak"""")
        val pair = listOf(bottom, soak)
        val before = weekly(bottom) + weekly(soak)
        assertEquals(listOf(SitterMethod.Bottom, SitterMethod.Soak), board(pair, before).soilCheckMethods())
        val afterBottom = before + CareLog(id(80), bottom.id, today)
        assertEquals(listOf(SitterMethod.Soak), board(pair, afterBottom).soilCheckMethods())
        val afterBoth = board(pair, afterBottom + CareLog(id(81), soak.id, today))
        assertTrue(afterBoth.waterNow.isEmpty())
        assertNull(afterBoth.soilCheckMethods())
    }
}
