package app.stikling.core.lights

import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.rooms.RoomReader
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class RoomReadingCurveTest {
    private fun id(n: Int) = "c6000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun rec(n: Int, extra: JsonObjectBuilder.() -> Unit) = buildJsonObject { put("id", id(n)); extra() }
    private val rooms = listOf(
        rec(1) { put("name", "Room") }, rec(2) { put("roomId", id(1)); put("name", "Shelf") },
        rec(3) { put("mergedIntoId", id(2)); put("deletedAt", "2026-01-01T10:00:00Z") },
        rec(4) { put("name", "Other") },
    )
    private fun plant(n: Int, at: Int, light: String?, extra: JsonObjectBuilder.() -> Unit = {}) = rec(n) {
        put("placeId", id(at)); light?.let { put("LikesLight", it) }; extra()
    }
    private fun reading(n: Int, at: Int, d: Int, lux: Int?, extra: JsonObjectBuilder.() -> Unit = {}) = rec(n) {
        put("day", "2026-10-" + d.toString().padStart(2, '0')); put("placeId", id(at))
        lux?.let { put("lux", it) }; extra()
    }
    private fun days(at: Int, vararg lux: Int) = lux.mapIndexed { i, value -> reading(30 + i, at, i + 1, value) }

    private suspend fun curves(plants: List<JsonObject>, readings: List<JsonObject>, at: Int = 1): List<RoomReadingCurve> {
        val store = TodayStore(buildJsonObject {
            put("places", JsonArray(rooms)); put("plants", JsonArray(plants)); put("placeReadings", JsonArray(readings))
        })
        return RoomReader(store, store.space, TimeZone.UTC).page(id(at), "da", withReadings = true)!!.climate!!.curves
    }

    @Test fun noMeasurementsOrUnderThreeDistinctDaysShowsNoCurve() = runTest {
        assertTrue(curves(emptyList(), emptyList()).isEmpty())
        assertTrue(curves(emptyList(), days(1, 2000, 3000) + reading(99, 1, 2, 5000)).isEmpty())
        assertTrue(curves(emptyList(), days(1, 1, 2, 3), at = 2).isEmpty()) // no inherited curve
        assertTrue(curves(emptyList(), days(2, 1, 2, 3)).isEmpty()) // a room doesn't borrow a spot's
        val noPlants = curves(emptyList(), days(1, 0, 1000, 20000)).single()
        assertEquals(3, noPlants.points.size)
        assertNull(noPlants.band)
        assertNull(noPlants.area)
    }

    @Test fun anyPlantInRoomContributesItsPreferenceButOnlyItsOwnSpotShowsIt() = runTest {
        val plants = listOf(plant(11, 1, "Medium"), plant(12, 3, "BrightIndirect"),
            plant(13, 1, "Low") { put("deletedAt", "2026-10-01T00:00:00Z") },
            plant(14, 2, "Low") { put("livesElsewhere", true) },
            plant(15, 2, "Low") { put("pottedWithPlantId", id(11)) },
            plant(16, 2, "DirectSun") { put("status", "Sold") }, plant(17, 4, "DirectSun"),
            plant(18, 2, null) { put("light", "DirectSun") })
        val readings = days(1, 1000, 6000, 15000) + (1..3).map { reading(40 + it, 3, it, 5000 * it) }
        assertEquals(RoomLuxBand(2153, 10764), curves(plants, readings).single().band)
        val shelf = curves(plants, readings, 2).single()
        assertEquals(RoomLuxBand(5382, 10764), shelf.band)
        assertEquals(shelf, curves(plants, readings, 3).single())
        // A changed placement changes the next snapshot; the old preference is no longer counted.
        assertEquals(RoomLuxBand(2153, 5382), curves(plants - plants[1] + plant(12, 4, "BrightIndirect"), readings).single().band)
    }

    @Test fun futureMediumMustNotHideTheWantedLuxBand() = runTest {
        val plants = listOf(plant(11, 1, "Medium") { put("medium", 91) })
        assertEquals(RoomLuxBand(2153, 5382), curves(plants, days(1, 2000, 4000, 6000)).single().band)
    }

    @Test fun futureGrowingSeasonMustNotHideTheWantedLuxBand() = runTest {
        val plants = listOf(plant(11, 1, "Medium") { put("growingSeason", 91) })
        assertEquals(RoomLuxBand(2153, 5382), curves(plants, days(1, 2000, 4000, 6000)).single().band)
    }

    @Test fun futureLightUsesWebFallbackAtTheLowestAndHighestOrdinal() = runTest {
        val read = days(1, 2000, 4000, 6000)
        val future = plant(11, 1, null) { put("likesLight", 91) }
        val medium = plant(12, 1, null) { put("likesLight", 1) }
        assertEquals(RoomLuxBand(0, null), curves(listOf(future), read).single().band)
        assertEquals(RoomLuxBand(2153, null), curves(listOf(future, medium), read).single().band)
        val earlier = plant(11, 1, null) { put("likesLight", -1) }
        assertEquals(RoomLuxBand(0, 5382), curves(listOf(earlier, medium), read).single().band)
    }

    @Test fun futureValuesDoNotBypassTheActivePlacedPlantFilters() = runTest {
        val active = plant(11, 3, "Medium") { put("medium", 91); put("growingSeason", 91) }
        val others = listOf(
            plant(12, 3, null) { put("likesLight", 91); put("deletedAt", "2026-10-01T00:00:00Z") },
            plant(13, 3, null) { put("likesLight", 91); put("status", "Sold") },
            plant(14, 3, null) { put("likesLight", 91); put("status", 91) },
            plant(15, 3, null) { put("likesLight", 91); put("livesElsewhere", true) },
            plant(16, 3, null) { put("likesLight", 91); put("pottedWithPlantId", id(11)) },
            plant(17, 3, null) { put("medium", 91) },
            plant(18, 4, null) { put("likesLight", 91) },
        )
        val read = days(2, 2000, 4000, 6000)
        assertEquals(RoomLuxBand(2153, 5382), curves(listOf(active) + others, read, 2).single().band)
        assertNull(curves(others, read, 2).single().band)
    }

    @Test fun afterMovingAllPlantsTheReadingLineStaysOnTheSameScale() = runTest {
        val read = days(1, 1000, 4000, 6000)
        val before = curves(listOf(plant(19, 2, "Medium")), read).single()
        val after = curves(listOf(plant(19, 4, "Medium")), read).single()
        assertEquals(before.points, after.points)
        val area = assertNotNull(before.area)
        assertEquals(0.1 + (6000 - 5382) / 5000.0 * 0.8, area.top, 1e-8)
        assertEquals(0.1 + (6000 - 2153) / 5000.0 * 0.8, area.bottom, 1e-8)
        assertNull(after.area)
    }

    @Test fun clippedBandIncludesTouchingBoundariesAndFlatLinesButNotOutsideRanges() = runTest {
        val high = listOf(plant(11, 1, "DirectSun"))
        val low = listOf(plant(11, 1, "Low"))
        val atBoundary = curves(high, days(1, 10764, 10764, 10764)).single()
        assertEquals(RoomBandArea(0.0, 1.0), atBoundary.area)
        assertTrue(atBoundary.points.all { it.y == 0.5 })
        assertNull(curves(high, days(1, 30, 150, 10763)).single().area)
        val open = curves(high, days(1, 1000, 10764, 14000)).single()
        assertEquals(RoomLuxBand(10764, null), open.band)
        assertEquals(0.0, open.area!!.top)
        assertNull(curves(low, days(1, 2154, 6000, 9000)).single().band)
        val touching = curves(low, days(1, 2153, 6000, 9000)).single()
        val touched = assertNotNull(touching.area)
        assertEquals(0.9, touched.top, 1e-8)
        assertEquals(1.0, touched.bottom)
    }

    @Test fun latestOfEachDayPerMeasureThenTimeAndCreationAndNoBandForOtherMeasures() = runTest {
        val measure = listOf(
            reading(31, 1, 1, 1) { put("humidityPercent", 50); put("temperatureC", 10) },
            reading(32, 1, 1, 1000) { put("time", "12:04"); put("createdAt", "2026-10-01T08:01:00Z") },
            reading(33, 1, 1, 700) { put("time", "12:04"); put("createdAt", "2026-10-01T08:00:00Z") },
            reading(34, 1, 2, 2153) { put("temperatureC", 20); put("humidityPercent", 40) },
            reading(35, 1, 5, 5382) { put("temperatureC", 21.5); put("humidityPercent", 42) },
            reading(36, 1, 6, 75000) { put("deletedAt", "2026-10-07T00:00:00Z") })
        val (light, temp, hum) = curves(listOf(plant(11, 1, "Medium")), measure)
        assertEquals(RoomMeasure.entries.toList(), listOf(light.measure, temp.measure, hum.measure))
        assertEquals(listOf(32, 34, 35).map(::id), light.points.map { it.reading.id })
        assertEquals(0.2666666667, light.points[1].x, 1e-8) // dates, not equally spaced
        assertEquals(id(31), temp.points.first().reading.id)
        assertNull(temp.band); assertNull(hum.area)
        val da = PlantFormUnits(inches = true, fahrenheit = true, danish = true)
        val metric = PlantFormUnits(danish = true)
        assertEquals("500 fc", light.highest.reading.values.label(RoomMeasure.Light, da))
        assertEquals("5.382 lux", light.highest.reading.values.label(RoomMeasure.Light, metric))
        assertEquals("70,7 °F", temp.highest.reading.values.label(RoomMeasure.Temperature, da))
        assertEquals("42%", hum.points.last().reading.values.label(RoomMeasure.Humidity, metric))
    }
}
