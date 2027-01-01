package app.stikling.core.lights

import app.stikling.core.care.GrowingSeason
import app.stikling.core.care.enumNumber
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.LightLevel
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.model.inAnyCase
import app.stikling.core.today.Places
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.datetime.LocalDate

/** The local snapshot behind the tiles and chart. Only the tiles may borrow a parent room's reading. */
data class RoomClimate(val latest: Map<RoomMeasure, RoomCondition>, val curves: List<RoomReadingCurve>)

/** Bounds are stored lux. Direct sun has no finite upper limit. */
data class RoomLuxBand(val low: Int, val high: Int?)

/** The visible portion of a band, from 0 (top) to 1 (bottom) of the drawing area. */
data class RoomBandArea(val top: Double, val bottom: Double)

private val lowLux = listOf(0, MEDIUM_LUX, BRIGHT_LUX, DIRECT_LUX)

private fun wantedLux(levels: List<Int>): RoomLuxBand? {
    val first = levels.minOrNull() ?: return null
    val last = levels.max()
    // Web sorts the actual enum numbers, then asks LightGuess.LuxRange for each endpoint.
    // Unknown numbers have an open 0..infinity range. Avoid overflow of the upper enum number.
    return RoomLuxBand(lowLux.getOrNull(first) ?: 0,
        if (last in 0 until lowLux.lastIndex) lowLux[last + 1] else null)
}

/** The usual plant projection rejects future enum numbers. In the chart alone, let the stored
 * light ordinal survive just as the web model does. A disposable validation view substitutes
 * only the unknown numbers that don't affect membership or the position of this plant.
 * Never save that view or change what other screens list. */
internal fun lightPreference(
    stored: JsonObject, plant: Plant?, reader: RecordReader, places: Places, placeId: String,
): Int? {
    fun inRoom(p: Plant) = !p.isDeleted && p.inCollection && places.isIn(p.placeId, placeId)
    if (plant != null) return plant.likesLight?.ordinal?.takeIf { inRoom(plant) }
    return try {
        val fields = stored.inAnyCase(setOf("medium", "growingSeason", "likesLight"))
        val light = fields.enumNumber("likesLight", LightLevel.entries, null, nullable = true) ?: return null
        val medium = fields.enumNumber("medium", GrowingMedium.entries, GrowingMedium.Soil.ordinal, nullable = false)
        val season = fields.enumNumber("growingSeason", GrowingSeason.entries, null, nullable = true)
        val replacements = buildMap {
            if (medium != null && medium !in GrowingMedium.entries.indices)
                put("medium", JsonPrimitive(GrowingMedium.Other.name))
            if (season != null && season !in GrowingSeason.entries.indices) put("growingSeason", JsonNull)
            if (light !in LightLevel.entries.indices) put("likesLight", JsonNull)
        }
        // If this wasn't an unknown enum number, keep the same unreadable-record result as RoomReader.
        if (replacements.isEmpty()) return null
        val candidate = reader.decode<Plant>(JsonObject(fields + replacements))
        light.takeIf { candidate != null && inRoom(candidate) }
    } catch (_: IllegalArgumentException) {
        null
    }
}

data class RoomCurvePoint(val reading: RoomMeterRow, val value: Double, val x: Double, val y: Double)

/** Coordinates, including the band, use the points' scale (LineChart.razor), not the preferred range. */
data class RoomReadingCurve(
    val measure: RoomMeasure,
    val points: List<RoomCurvePoint>,
    val band: RoomLuxBand?,
    val area: RoomBandArea?,
) {
    val lowest = points.minBy { it.value }
    val highest = points.maxBy { it.value }
}

private fun RoomReadingValues.value(measure: RoomMeasure): Double? = when (measure) {
    RoomMeasure.Light -> lux?.toDouble()
    RoomMeasure.Temperature -> temperatureC?.toDouble()
    RoomMeasure.Humidity -> humidity?.toDouble()
}

/** PlaceReadingService.Curves takes each measure's newest reading on each of at least three days. */
internal fun readingCurves(own: List<RoomMeterRow>, levels: List<Int>): List<RoomReadingCurve> {
    val newest = own.sortedWith(newestReading)
    val wanted = wantedLux(levels)
    return RoomMeasure.entries.mapNotNull { measure ->
        val days = linkedMapOf<LocalDate, Pair<RoomMeterRow, Double>>()
        for (row in newest) {
            val value = row.values.value(measure) ?: continue
            if (row.day !in days) days[row.day] = row to value
        }
        if (days.size < 3) return@mapNotNull null
        val rows = days.values.toList().asReversed()
        val low = rows.minOf { it.second }
        val high = rows.maxOf { it.second }
        val first = rows.first().first.day.toEpochDays()
        val span = rows.last().first.day.toEpochDays() - first
        fun y(value: Double) = if (high == low) 0.5 else 0.1 + (high - value) / (high - low) * 0.8
        val points = rows.map { (row, value) ->
            // The first and last point are 10/300 of the plot width in from the edge on web.
            val x = (10.0 + 280.0 * (row.day.toEpochDays() - first) / span) / 300.0
            RoomCurvePoint(row, value, x, y(value))
        }
        val band = wanted?.takeIf { measure == RoomMeasure.Light && it.low <= high &&
            (it.high == null || it.high >= low) }
        val area = band?.let {
            if (high == low) RoomBandArea(0.0, 1.0)
            else RoomBandArea(it.high?.let { upper -> y(upper.toDouble()).coerceIn(0.0, 1.0) } ?: 0.0,
                y(it.low.toDouble()).coerceIn(0.0, 1.0))
        }
        RoomReadingCurve(measure, points, band, area)
    }
}
