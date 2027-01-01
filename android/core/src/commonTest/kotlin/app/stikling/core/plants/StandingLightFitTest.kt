package app.stikling.core.plants

import app.stikling.core.model.LightLevel
import app.stikling.core.problems.LightFit
import app.stikling.core.problems.standingLightFit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StandingLightFitTest {
    @Test fun unsetValuesAndEqualLevelsNeverInventAMismatch() {
        for (level in LightLevel.entries) {
            assertNull(standingLightFit(null, level))
            assertNull(standingLightFit(level, null))
            assertNull(standingLightFit(level, level))
        }
        assertNull(standingLightFit(null, null))
    }

    @Test fun eachRecordedPairAgreesWithTheWebOrdering() {
        val levels = listOf(LightLevel.Low, LightLevel.Medium, LightLevel.BrightIndirect, LightLevel.DirectSun)
        for ((i, stands) in levels.withIndex()) for ((j, likes) in levels.withIndex())
            assertEquals(when { i < j -> LightFit.Darker; i > j -> LightFit.Brighter; else -> null },
                standingLightFit(stands, likes))
    }
}
