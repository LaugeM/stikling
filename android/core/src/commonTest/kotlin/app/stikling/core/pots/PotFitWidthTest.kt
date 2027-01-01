package app.stikling.core.pots

import kotlin.test.Test
import kotlin.test.assertEquals

class PotFitWidthTest {
    @Test fun eitherDecimalSignReachesTheSameComparisonIncludingInches() {
        val width = PotFitWidth()
        assertEquals(PotFitWidth("7.5"), width.change(" +7,5 ", inches = false))
        assertEquals(PotFitWidth("7.5"), width.change("7.50", inches = false))
        assertEquals(PotFitWidth("19.05"), width.change("7,5", inches = true))
        assertEquals(PotFitWidth("1.27"), width.change(".5", inches = true))
    }

    @Test fun aRefusedWidthKeepsTheLastFitAndCanBeCorrected() {
        val width = PotFitWidth().change("7,5", inches = false)
        for (text in listOf("7,,5", "7.5 cm", "1e2", "+", "1,000.50", "123456789012345678901234567890")) {
            assertEquals(PotFitWidth("7.5", PotFitWidth.Problem.NotNumber), width.change(text, inches = false), text)
        }
        val refused = width.change("-1", inches = true)
        assertEquals(PotFitWidth("7.5", PotFitWidth.Problem.BelowZero), refused)
        assertEquals(PotFitWidth("5.08"), refused.change("2", inches = true))
        assertEquals(PotFitWidth("7.5", PotFitWidth.Problem.NotNumber),
            width.change("79228162514264337593543950335", inches = true))
    }

    @Test fun zeroOrAnEmptyBoxDeliberatelyClearsTheComparison() {
        val refused = PotFitWidth().change("10", inches = false).change("?", inches = false)
        for (text in listOf("", "   ", "0", "-0,00")) {
            assertEquals(PotFitWidth(), refused.change(text, inches = false), text)
        }
    }
}
