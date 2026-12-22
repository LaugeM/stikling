package app.stikling.core.photos

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.TimeZone

class PhotoDatesNamedZonesJvmTest {
    @Test
    fun everyCaseMatchesTheWebAlsoAroundTheClockChanges() {
        assertEquals(photoCases("photo-dates").size, checkPhotoDates { TimeZone.of(it) })
    }
}
