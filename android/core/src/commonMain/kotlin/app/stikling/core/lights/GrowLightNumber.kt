package app.stikling.core.lights

import app.stikling.core.model.DotNetText
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** The value and warning for a wattage or daily schedule typed in the grow-light sheet. */
class GrowLightNumber private constructor(
    private val value: JsonPrimitive = JsonNull,
    val problem: Problem? = null,
) {
    enum class Problem { GroupedWatts, NotANumber, WattsRange, HoursRange }

    /** Only an empty box may clear a stored value. A rejected edit must stop before any writes. */
    fun forSave(): JsonPrimitive {
        require(problem == null)
        return value
    }

    companion object {
        private val decimal = Regex("""[+-]?(?:[0-9]+(?:[.,][0-9]*)?|[.,][0-9]+)""")
        private val grouped = Regex("""[+-]?[1-9][0-9]{0,2}([.,][0-9]{3})+""")

        fun watts(text: String?) = read(text, watts = true)
        fun hours(text: String?) = read(text, watts = false)

        private fun read(text: String?, watts: Boolean): GrowLightNumber {
            val box = DotNetText.trim(text.orEmpty())
            if (box.isEmpty()) return GrowLightNumber()
            if (watts && grouped.matches(box)) return GrowLightNumber(problem = Problem.GroupedWatts)
            // TypedNumber.TryRead accepts either decimal mark and a leading sign, not JSON exponents.
            if (!decimal.matches(box)) return GrowLightNumber(problem = Problem.NotANumber)
            val amount = try {
                webAmount(JsonPrimitive(box.replace(',', '.')))
            } catch (_: IllegalArgumentException) {
                return GrowLightNumber(problem = Problem.NotANumber)
            }
            val whole = amount.whole.toIntOrNull()
            if (watts) {
                if (whole == null || amount.negative || whole > 5000) return GrowLightNumber(problem = Problem.WattsRange)
                val rounded = whole + if ((amount.fraction.firstOrNull() ?: '0') >= '5') 1 else 0
                return if (rounded in 1..5000) GrowLightNumber(JsonPrimitive(rounded))
                    else GrowLightNumber(problem = Problem.WattsRange)
            }
            val fraction = amount.fraction.trimEnd('0')
            if (amount.negative || whole == null || whole > 24 ||
                fraction.isNotEmpty() && (fraction != "5" || whole == 24)) return GrowLightNumber(problem = Problem.HoursRange)
            return GrowLightNumber(if (whole == 0 && fraction.isEmpty()) JsonPrimitive(0) else amount.json)
        }

        /** TypedNumber.Show: show the stored decimal without trailing zeros or an exponent before editing. */
        fun shownHours(stored: String): String = if (stored.isEmpty()) "" else try {
            webAmount(JsonPrimitive(stored)).display
        } catch (_: IllegalArgumentException) {
            stored // Leave unreadable text visible rather than making it look empty.
        }
    }
}
