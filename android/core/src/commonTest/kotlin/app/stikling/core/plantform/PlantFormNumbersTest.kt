package app.stikling.core.plantform

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlantFormNumbersTest {
    /**
     * A price reads a group of exactly three digits after the language's thousands mark as thousands, so Danish
     * "1.500" and English "1,500" are 1500, while "1.5" and "1,5" still mean one and a half. A mix that can't be
     * read is refused, as now.
     */
    @Test
    fun aPriceReadsThousandsInTheLanguagesOwnMarks() {
        val cases: List<Triple<String, Boolean, Double?>> = listOf(
            Triple("1.500", true, 1500.0),
            Triple("12.500.000", true, 12500000.0),
            Triple("1.500,50", true, 1500.50),
            Triple("1.5", true, 1.5),
            Triple("1,5", true, 1.5),
            Triple("1,500", true, 1.5),
            Triple("1.500.50", true, null),
            Triple("1,500.50", true, null),
            Triple("1,500", false, 1500.0),
            Triple("12,500,000", false, 12500000.0),
            Triple("1,500.50", false, 1500.50),
            Triple("1.500", false, 1.5),
            Triple("1,5", false, 1.5),
            Triple("1.5", false, 1.5),
            Triple("1.500,50", false, null),
            Triple("1,500,50", false, null),
        )
        for ((typed, danish, expected) in cases) {
            val value = PlantFormUnits(danish = danish).read("pricePaid", typed)
            if (expected == null) assertNull(value, "\"$typed\" danish=$danish")
            else assertEquals(expected, (value as? JsonPrimitive)?.doubleOrNull, "\"$typed\" danish=$danish")
        }
    }

    @Test
    fun aPlainNumberGoesByTheRuleOfAPrice() {
        val cases: List<Triple<String, Boolean, String?>> = listOf(
            Triple(" 1.500 ", true, "1500"),
            Triple("1.500,50", true, "1500.50"),
            Triple(",5", true, "0.5"),
            Triple("1.5", true, "1.5"),
            Triple("1,500", false, "1500"),
            Triple("-1.500", true, "-1500"),
            Triple("", true, null),
            Triple("five", false, null),
        )
        for ((typed, danish, expected) in cases) {
            assertEquals(expected, PlantFormUnits(danish = danish).inOwnMarks(typed), "\"$typed\" danish=$danish")
        }
    }

    /** Sizes and measurements keep the rule they have, whatever the language. */
    @Test
    fun aSizeKeepsTheRuleItHas() {
        for (danish in listOf(true, false)) {
            val value = PlantFormUnits(danish = danish).read("reservoirFillCm", "1.500")
            assertEquals(1.5, (value as? JsonPrimitive)?.doubleOrNull, "danish=$danish")
        }
    }
}
