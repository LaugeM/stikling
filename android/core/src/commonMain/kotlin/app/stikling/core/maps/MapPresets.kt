package app.stikling.core.maps

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

/** The editor shows the chosen position in metres/shares, independently of the person's display unit. */
object MapPresets {
    fun alongSelected(along: Double, choice: Double) = abs(along - choice) < .005

    fun heightAt(ceiling: Double, share: Double) = round(ceiling * share * 100) / 100

    // Compare with the intended height. A very thick shelf may fit none of the three presets.
    fun heightSelected(ceiling: Double, height: Double, share: Double) =
        abs(height - heightAt(ceiling, share)) < .005

    /** Only a write is clamped. Round the upper limit as in RoomMap.RaisedLimits. */
    fun raised(ceiling: Double, thickness: Double, value: Double): Double {
        val limit = max(.1, round((ceiling - .2 - thickness) * 1000) / 1000)
        return (round(value * 100) / 100).coerceIn(.1, limit)
    }
}
