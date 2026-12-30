package app.stikling.core.today

import app.stikling.core.model.Feed
import app.stikling.core.settings.WaterCheck
import kotlinx.serialization.Serializable

/** What a person picked, never a copy of the collection. Stored on this phone for the day. */
@Serializable
data class WaterPassChoice(
    val dryByTouch: Map<String, Boolean> = emptyMap(),
    val roundFeed: String? = null,
    /** A key with a null value is an explicit "No feed". No key means this plant still follows its default. */
    val overrides: Map<String, String?> = emptyMap(),
) {
    fun feed(row: PassRow, options: List<Feed>): Feed? {
        val pick = if (row.plant.id in overrides) overrides[row.plant.id] else row.defaultFeed?.id ?: roundFeed
        return options.find { it.id == pick }
    }

    /** In soil mode a touch wins over a measurement. In meter mode today's reading comes first. */
    fun answer(key: String, check: WaterCheck, reading: RoundReading?, dryReading: Boolean, stillDamp: Boolean): PassAnswer? {
        val touch = if (stillDamp) false else dryByTouch[key]
        val byHand = touch?.let { PassAnswer(it, null) }
        val byMeter = reading?.let { PassAnswer(dryReading, it.value) }
        return if (check == WaterCheck.Soil) byHand ?: byMeter else byMeter ?: byHand
    }
}

data class PassAnswer(val dry: Boolean, val reading: Int?)
