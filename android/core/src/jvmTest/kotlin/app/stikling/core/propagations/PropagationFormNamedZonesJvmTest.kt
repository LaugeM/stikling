package app.stikling.core.propagations

import app.stikling.core.sync.string
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.TimeZone

class PropagationFormNamedZonesJvmTest {
    @Test
    fun aBatchStartedOnTheDayTheClockChangesIsDatedAsOnTheWeb() {
        assertEquals(10, checkFormCreates("propagation-form-zones") { TimeZone.of(it["zone"].string!!) })
    }
}
