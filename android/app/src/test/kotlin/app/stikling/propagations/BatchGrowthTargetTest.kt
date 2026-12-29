package app.stikling.propagations

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BatchGrowthTargetTest {
    @Test fun exactReadingWithOrWithoutThePinnedLatestNote() {
        assertEquals(1, batchGrowthTarget("pinned", "pinned", listOf("earlier", "same-day")))
        assertEquals(4, batchGrowthTarget("same-day", "pinned", listOf("earlier", "same-day")))
        assertEquals(3, batchGrowthTarget("same-day", null, listOf("earlier", "same-day")))
    }
    @Test fun missingReadingNeverSelectsANeighbour() {
        assertNull(batchGrowthTarget("deleted", null, emptyList()))
        assertNull(batchGrowthTarget("deleted", "pinned", listOf("newer")))
    }
}
