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

    @Test
    fun onlyTheAmountsOfSavedDosesChange() {
        val saved = "Silica, 0.5 ml/L + Bloom 7.5, 2.5 drops per 1.5 L + Mix 1.5 ml · gave 0.5 L"
        assertEquals("Silica, 0,5 ml/L + Bloom 7.5, 2,5 drops per 1,5 L + Mix 1.5 ml · gave 0.5 L", shownDoses(saved, "da"))
        assertEquals(saved, shownDoses(saved, "en"))
    }
}
