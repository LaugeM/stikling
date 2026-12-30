package app.stikling.core.text

import kotlin.test.Test
import kotlin.test.assertEquals

class ShownNumberTest {
    @Test
    fun theDecimalSignFollowsTheLanguage() {
        for (danish in listOf("da", "da-DK", "DA")) assertEquals("7,5", shownNumber("7.5", danish))
        for (other in listOf("en", "en-GB", "dag")) assertEquals("7.5", shownNumber("7.5", other))
        assertEquals("-0,25", shownNumber("-0.25", "da"))
        assertEquals("7", shownNumber("7", "da"))
    }
}
