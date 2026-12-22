package app.stikling.core.today

import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals

class TodayEdgesZoneGoldenVectorsTest {
    @Test
    fun copenhagenClockChangesAndMidnightMatchCore() = runTest {
        assertEquals(6, checkTodayEdges("Europe/Copenhagen", TimeZone.of("Europe/Copenhagen")))
    }
}
